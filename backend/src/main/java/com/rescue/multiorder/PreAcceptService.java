package com.rescue.multiorder;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rescue.agent.ActionLog;
import com.rescue.agent.PendingActions;
import com.rescue.dto.ApiResponse;
import com.rescue.service.PreDispatchService;
import com.rescue.service.PreDispatchService.Accepted;
import com.rescue.service.PreDispatchService.Result;
import com.rescue.util.PlatformTime;
import jakarta.annotation.PreDestroy;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

/**
 * 多任务预派单页的「接单」：替各家救援公司的调度报 技师 + 车 + 预计到达，在后台一条一条提交，
 * 关页面、换设备、后端重启都接着做。每人一份，结果按 订单 × 公司 留最近一次，列表上看得到。
 *
 * <p>每条先落库再动平台。没收到平台回答、或者重启前正在报的那条，直接再报一次就行：平台每家只收一次，
 * 而且 {@link PreDispatchService#accept} 以预派单名单为准，不会重复也不会误报失败。</p>
 */
@Slf4j
@Service
public class PreAcceptService {

    /** 后台记录里的工具名 */
    static final String TOOL = "pre_accept";
    static final int MAX_ENTRIES = 1000;
    /** 连着这么多条都没报上去（连不上平台、账号登不上）就停：后面的多半也一样 */
    static final int SILENT_LIMIT = 3;
    private static final int READERS = 4;
    /** 打开弹窗时最多等平台这么久，没查到的写在提示里 */
    private final long planWaitMs;
    private static final long LEAVE_WAIT_MS = 7_000;
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** 还没报过 */
    static final String TODO = "todo";
    static final String QUEUED = "queued";
    static final String SENDING = "sending";
    static final String OK = "ok";
    static final String FAIL = "fail";
    /** 停了，没轮到 */
    static final String LEFT = "left";

    /** 一单 × 一家被预派的公司 */
    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Entry {
        private String caseId;
        private long orgId;
        private String orgName = "";
        /** 平台给的接单截止时间 */
        private String deadline = "";
        /** 本系统有没有这家的调度账号；没有的只能看 */
        private boolean hasAccount;
        private String jisId = "";
        private String jisName = "";
        private Long vehId;
        private String vehNo = "";
        /** 预计到达（分钟） */
        private Integer minutes;
        private String state = TODO;
        private String message = "";
        /** 是不是最近这一次提交的，跑完写总结用 */
        private boolean current;

        private boolean same(Entry o) {
            return orgId == o.orgId && caseId.equals(o.caseId);
        }

        private boolean waiting() {
            return QUEUED.equals(state) || SENDING.equals(state);
        }
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Job {
        private int total;
        private int done;
        private int ok;
        private int fail;
        private int intervalMs;
        private boolean stop;
        /** 没做完就停的原因 */
        private String message;
        private String startedAt;
        private String finishedAt;

        public String getState() {
            return finishedAt != null ? "finished" : stop ? "stopping" : "running";
        }
    }

    /** 一个人的接单记录；读写都要锁住它 */
    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Run {
        private String owner;
        private List<Entry> entries = new ArrayList<>();
        private Job job;

        boolean active() {
            return job != null && job.finishedAt == null;
        }
    }

    private final PreAcceptStore store;
    private final PreDispatchService platform;
    private final ObjectMapper mapper;
    private ActionLog actionLog = ActionLog.NOOP;
    private final Map<String, Run> runs = new ConcurrentHashMap<>();
    private volatile boolean leaving;
    private final ExecutorService pool = Executors.newCachedThreadPool(r -> daemon(r, "pre-accept"));
    private final ExecutorService readers = Executors.newFixedThreadPool(READERS, r -> daemon(r, "pre-accept-read"));

    @Autowired
    public PreAcceptService(PreAcceptStore store, PreDispatchService platform, ObjectMapper mapper) {
        this(store, platform, mapper, 60_000);
    }

    PreAcceptService(PreAcceptStore store, PreDispatchService platform, ObjectMapper mapper, long planWaitMs) {
        this.store = store;
        this.platform = platform;
        this.mapper = mapper;
        this.planWaitMs = planWaitMs;
    }

    @Autowired(required = false)
    void setActionLog(ActionLog actionLog) {
        this.actionLog = actionLog;
    }

    // ── 查 ──────────────────────────────────────────────────────

    /** {@code accept} = 接单进度，没接过没有；{@code pre} = 订单号 → 各公司最近一次的结果 */
    public Map<String, Object> view(String owner) {
        Run r = run(owner);
        synchronized (r) {
            Map<String, List<JsonNode>> byCase = new LinkedHashMap<>();
            for (Entry e : r.getEntries()) byCase.computeIfAbsent(e.getCaseId(), k -> new ArrayList<>()).add(mapper.valueToTree(e));
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("accept", r.getJob() == null ? null : mapper.valueToTree(r.getJob()));
            out.put("pre", byCase);
            return out;
        }
    }

    /**
     * 打开弹窗要的东西：这些单预派给了哪几家、各家能派哪些技师、预计到达的选项。只读平台；
     * 平台上已经接过的顺手记下来，列表上就看得到。
     */
    public Map<String, Object> plan(String owner, List<String> caseIds) {
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(planWaitMs);
        List<Entry> entries = new ArrayList<>();
        Map<String, List<String>> missing = new LinkedHashMap<>(); // 原因 → 哪些单
        List<String> ids = caseIds.stream().distinct().toList();
        List<ApiResponse<List<Map<String, Object>>>> lists = readAll(ids, platform::info, end);
        for (int i = 0; i < ids.size(); i++) {
            List<Map<String, Object>> list = lists.get(i).getData();
            if (list == null || list.isEmpty()) {
                missing.computeIfAbsent(list == null ? lists.get(i).getMsg() : "平台上还没有预派单记录", k -> new ArrayList<>()).add(ids.get(i));
            } else {
                for (Map<String, Object> m : list) entries.add(entry(ids.get(i), m));
            }
        }
        remember(owner, entries);
        List<String> notes = new ArrayList<>();
        missing.forEach((why, which) -> notes.add(why + "：" + String.join("、", which.subList(0, Math.min(5, which.size())))
                + (which.size() > 5 ? " 等 " + which.size() + " 单" : "")));

        Map<Long, String> orgs = new LinkedHashMap<>();
        for (Entry e : entries) if (e.isHasAccount()) orgs.putIfAbsent(e.getOrgId(), e.getCaseId());
        List<Long> orgIds = List.copyOf(orgs.keySet());
        List<ApiResponse<List<Map<String, Object>>>> vehs = readAll(orgIds, id -> platform.vehicles(id, orgs.get(id)), end);
        Map<Long, List<Map<String, Object>>> vehicles = new LinkedHashMap<>();
        for (int i = 0; i < orgIds.size(); i++) {
            List<Map<String, Object>> v = vehs.get(i).getData();
            if (v == null) notes.add("公司 " + orgIds.get(i) + " 能派的技师没查到：" + vehs.get(i).getMsg());
            vehicles.put(orgIds.get(i), v == null ? List.of() : v);
        }
        ApiResponse<List<Map<String, Object>>> arrive = platform.arriveOptions();
        if (arrive.getData() == null) notes.add("预计到达的选项没查到：" + arrive.getMsg());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("accounts", platform.accounts());
        out.put("arriveOptions", arrive.getData() == null ? List.of() : arrive.getData());
        out.put("entries", entries);
        out.put("vehicles", vehicles);
        out.put("notes", notes);
        return out;
    }

    /** 几个查询一起做，结果按原顺序；查询自己出错、到点还没轮到的当作没查到 */
    private <K, T> List<ApiResponse<T>> readAll(List<K> keys, Function<K, ApiResponse<T>> read, long end) {
        List<Future<ApiResponse<T>>> going = new ArrayList<>();
        for (K k : keys) going.add(readers.submit(() -> read.apply(k)));
        List<ApiResponse<T>> out = new ArrayList<>();
        for (Future<ApiResponse<T>> f : going) {
            try {
                out.add(f.get(Math.max(0, end - System.nanoTime()), TimeUnit.NANOSECONDS));
            } catch (TimeoutException e) {
                f.cancel(true);
                out.add(ApiResponse.fail("平台太慢，没等到结果"));
            } catch (ExecutionException e) {
                out.add(ApiResponse.fail(e.getCause().getMessage()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("查询被打断", e);
            }
        }
        return out;
    }

    private static Entry entry(String caseId, Map<String, Object> m) {
        Entry e = new Entry();
        e.setCaseId(caseId);
        e.setOrgId(m.get("caseToOrgId") instanceof Number n ? n.longValue() : Long.parseLong(text(m.get("caseToOrgId"))));
        e.setOrgName(text(m.get("caseToOrgName")));
        e.setDeadline(text(m.get("acceptOrderStopTime")));
        e.setHasAccount(Boolean.TRUE.equals(m.get("hasAccount")));
        e.setJisId(text(m.get("jisId")));
        if (e.getJisId().isEmpty()) {
            if (!e.isHasAccount()) e.setMessage("没有这家的调度账号");
            return e;
        }
        e.setState(OK);
        e.setJisName(text(m.get("jisName")));
        e.setVehNo(text(m.get("vehNo")));
        e.setVehId(m.get("vehId") instanceof Number n ? n.longValue() : null);
        e.setMinutes(m.get("maybeArriveMinutes") instanceof Number n ? n.intValue() : null);
        String who = (text(m.get("reportAcctName")) + " " + text(m.get("reportTime"))).trim();
        e.setMessage("平台上已接单" + (who.isEmpty() ? "" : "（" + who + "）"));
        return e;
    }

    /** 平台上已经接过的记下来；还没接的带上本系统上一次失败的原因 */
    private void remember(String owner, List<Entry> fresh) {
        Run r = run(owner);
        synchronized (r) {
            boolean news = false;
            for (Entry e : fresh) {
                Entry old = r.getEntries().stream().filter(e::same).findFirst().orElse(null);
                if (OK.equals(e.getState())) {
                    if (r.active() || old != null && OK.equals(old.getState())) continue;
                    r.getEntries().remove(old);
                    r.getEntries().add(e);
                    news = true;
                } else if (old != null && FAIL.equals(old.getState())) {
                    e.setState(FAIL);
                    e.setMessage(old.getMessage());
                }
            }
            if (news) saveQuietly(r);
        }
    }

    // ── 接单 ────────────────────────────────────────────────────

    /**
     * 开始后台接单，立刻返回。
     *
     * @param inList 待发列表里现有的订单号；已经移走的单，以前的结果顺便清掉
     */
    public void start(String owner, List<Entry> picked, int intervalMs, Set<String> inList) {
        require(picked != null && !picked.isEmpty(), "没有要接的单");
        require(picked.size() <= MAX_ENTRIES, "一次最多接 " + MAX_ENTRIES + " 条");
        List<Entry> queue = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Entry in : picked) {
            require(inList.contains(in.getCaseId()), "订单 " + in.getCaseId() + " 不在列表里，刷新页面再试");
            require(in.getOrgId() > 0 && !text(in.getJisId()).isEmpty() && in.getVehId() != null && in.getMinutes() != null && in.getMinutes() > 0,
                    "订单 " + in.getCaseId() + " / 公司 " + in.getOrgId() + " 还没选技师或预计到达");
            require(seen.add(in.getCaseId() + "/" + in.getOrgId()), "订单 " + in.getCaseId() + " / 公司 " + in.getOrgId() + " 重复了");
            in.setHasAccount(true);
            in.setState(QUEUED);
            in.setMessage("");
            in.setCurrent(true);
            queue.add(in);
        }
        Run r = run(owner);
        synchronized (r) {
            if (r.active()) throw new IllegalStateException("上一次接单还没做完");
            List<Entry> before = r.getEntries();
            Job oldJob = r.getJob();
            List<Entry> next = new ArrayList<>();
            for (Entry e : before) {
                if (!inList.contains(e.getCaseId()) || seen.contains(e.getCaseId() + "/" + e.getOrgId())) continue;
                e.setCurrent(false);
                next.add(e);
            }
            next.addAll(queue);
            Job job = new Job();
            job.setTotal(queue.size());
            job.setIntervalMs(Math.max(0, Math.min(intervalMs, 10_000)));
            job.setStartedAt(now());
            r.setEntries(next);
            r.setJob(job);
            try {
                store.save(r); // 存不进库就不报：重启后会不知道哪些报过
            } catch (RuntimeException e) {
                r.setEntries(before);
                r.setJob(oldJob);
                throw new IllegalStateException("存不进数据库，没有开始接单：" + e.getMessage(), e);
            }
            pool.submit(() -> work(r, job));
            log.info("[pre-accept] {} 开始接单 {} 条", owner, job.getTotal());
        }
    }

    /** 手上这一条报完就停 */
    public void stop(String owner) {
        Run r = run(owner);
        synchronized (r) {
            if (!r.active()) return;
            r.getJob().setStop(true);
            saveQuietly(r);
            r.notifyAll();
        }
    }

    private void work(Run r, Job job) {
        try {
            int silent = 0;
            for (Entry e : List.copyOf(r.getEntries())) {
                synchronized (r) {
                    if (leaving || job.isStop()) break;
                    if (!e.waiting()) continue;
                    e.setState(SENDING);
                    store.save(r); // 先落库再报
                }
                Accepted a = accept(e);
                synchronized (r) {
                    boolean good = a.result() == Result.ACCEPTED;
                    e.setState(good ? OK : FAIL);
                    e.setMessage(text(a.message()));
                    job.setDone(job.getDone() + 1);
                    if (good) job.setOk(job.getOk() + 1);
                    else job.setFail(job.getFail() + 1);
                    silent = a.result() == Result.NO_ANSWER ? silent + 1 : 0;
                    boolean more = job.getDone() < job.getTotal();
                    if (more && silent >= SILENT_LIMIT) {
                        job.setMessage("连续 " + silent + " 条都没报上去（" + a.message() + "），剩下的先不接");
                        break;
                    }
                    saveQuietly(r);
                    if (more && !leaving && !job.isStop() && job.getIntervalMs() > 0) r.wait(job.getIntervalMs());
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            log.error("[pre-accept] {} 接单中断", r.getOwner(), e);
            synchronized (r) {
                job.setMessage("接单中断：" + e.getMessage());
            }
        }
        if (leaving) return; // 库里还是「在接单」，启动后接着做
        finish(r, job);
    }

    private Accepted accept(Entry e) {
        try {
            return platform.accept(e.getCaseId(), e.getOrgId(), e.getJisId(), e.getVehId(), e.getMinutes());
        } catch (RuntimeException ex) {
            log.error("[pre-accept] {} / {} 接单出错", e.getCaseId(), e.getOrgId(), ex);
            return new Accepted(Result.NO_ANSWER, "接单出错：" + ex.getMessage());
        }
    }

    private void finish(Run r, Job job) {
        synchronized (r) {
            for (Entry e : r.getEntries()) {
                if (!e.waiting()) continue;
                e.setState(LEFT);
                e.setMessage("停了，这条没有提交");
            }
            job.setFinishedAt(now());
            saveQuietly(r);
            log.info("[pre-accept] {} 接单结束：成功 {} 失败 {} 共 {}", r.getOwner(), job.getOk(), job.getFail(), job.getTotal());
            record(r, job);
        }
    }

    // ── 重启 / 关闭 ─────────────────────────────────────────────

    @EventListener(ApplicationReadyEvent.class)
    public void resume() {
        List<Run> left;
        try {
            left = store.active();
        } catch (RuntimeException e) {
            log.warn("[pre-accept] 读没接完的失败: {}", e.getMessage());
            return;
        }
        for (Run saved : left) {
            Run r = runs.computeIfAbsent(saved.getOwner(), k -> saved);
            if (!r.active()) continue;
            log.info("[pre-accept] {} 重启后接着接单 {}/{}", r.getOwner(), r.getJob().getDone(), r.getJob().getTotal());
            pool.submit(() -> work(r, r.getJob()));
        }
    }

    /** 后端正常关闭时等手上这一条做完，把结果记下来 */
    @PreDestroy
    void leave() {
        leaving = true;
        for (Run r : runs.values()) {
            synchronized (r) {
                r.notifyAll();
            }
        }
        pool.shutdown();
        try {
            if (!pool.awaitTermination(LEAVE_WAIT_MS, TimeUnit.MILLISECONDS)) log.warn("[pre-accept] 关闭时还有一条没做完，启动后重报");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ── 提醒 ────────────────────────────────────────────────────

    /** 记一条后台结果：右上角会弹提醒，AI助手的操作记录里也查得到。最后一行是一句话总结 */
    private void record(Run r, Job job) {
        try {
            List<String> lines = new ArrayList<>();
            for (Entry e : r.getEntries()) {
                if (!e.isCurrent() || LEFT.equals(e.getState())) continue;
                lines.add((OK.equals(e.getState()) ? "✓ " : "✗ ") + e.getCaseId() + " · " + (e.getOrgId() + " " + e.getOrgName()).trim() + "：" + e.getMessage());
            }
            int left = job.getTotal() - job.getDone();
            String last = "接单成功 " + job.getOk() + " 条，失败 " + job.getFail() + " 条" + (left > 0 ? "，没有提交 " + left + " 条" : "")
                    + (job.getMessage() == null ? "" : "。" + job.getMessage());
            lines.add(last);
            String status = job.getOk() == 0 && job.getFail() > 0 ? "failed" : job.getFail() > 0 || job.getMessage() != null ? "partial" : "done";
            PendingActions.Pending p = new PendingActions.Pending(UUID.randomUUID().toString(), r.getOwner(), TOOL,
                    new PendingActions.Proposal(MultiOrderService.LABELS.get(MultiOrderService.PRE) + " " + job.getTotal() + " 条" + ActionLog.BACKGROUND_MARK + "接单）", last, () -> null),
                    Instant.now(), "{}");
            actionLog.proposed(p);
            actionLog.finished(p.id(), status, Map.of("done", lines), "failed".equals(status) ? last : null,
                    Duration.between(LocalDateTime.parse(job.getStartedAt(), TS), PlatformTime.now()).toMillis());
        } catch (RuntimeException e) {
            log.warn("[pre-accept] 记操作记录失败: {}", e.getMessage());
        }
    }

    // ── 小工具 ──────────────────────────────────────────────────

    private Run run(String owner) {
        return runs.computeIfAbsent(owner, k -> Objects.requireNonNullElseGet(store.load(owner), () -> {
            Run r = new Run();
            r.setOwner(owner);
            return r;
        }));
    }

    /** 记进度：写不进去只打日志，内存里是对的，下一步还会再写 */
    private void saveQuietly(Run r) {
        try {
            store.save(r);
        } catch (RuntimeException e) {
            log.warn("[pre-accept] {} 进度写库失败: {}", r.getOwner(), e.getMessage());
        }
    }

    private static Thread daemon(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        return t;
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }

    private static String text(Object v) {
        return v == null ? "" : String.valueOf(v).trim();
    }

    private static String now() {
        return PlatformTime.now().format(TS);
    }
}
