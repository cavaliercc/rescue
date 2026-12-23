package com.rescue.reportrun;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rescue.agent.ActionLog;
import com.rescue.agent.PendingActions;
import com.rescue.multiorder.OrderSubmitter.Outcome;
import com.rescue.multiorder.OrderSubmitter.Result;
import com.rescue.reportrun.ReportRun.Detail;
import com.rescue.reportrun.ReportRun.Job;
import com.rescue.reportrun.ReportRun.Pick;
import com.rescue.reportrun.ReportRun.Source;
import com.rescue.reportrun.TrialOrder.Attempt;
import com.rescue.reportrun.TrialOrder.Trial;
import com.rescue.util.PlatformTime;
import jakarta.annotation.PreDestroy;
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
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.rescue.reportrun.ReportRun.ADD;
import static com.rescue.reportrun.ReportRun.CASES;
import static com.rescue.reportrun.ReportRun.FAIL;
import static com.rescue.reportrun.ReportRun.OK;
import static com.rescue.reportrun.ReportRun.PART;
import static com.rescue.reportrun.ReportRun.PENDING;
import static com.rescue.reportrun.ReportRun.RUNNING;
import static com.rescue.reportrun.ReportRun.SKIP;
import static com.rescue.reportrun.ReportRun.TODO;

/**
 * 「报备用例批量」和「新增报备」在后台跑，结果存在服务器上：刷新、关页面、换设备都不影响。
 * <ul>
 *   <li>建单、报备都<b>先落库再提交</b>，后端在中间重启也知道哪一步结果不明：建单按车牌到平台上找回来（{@link TrialOrder#lookUp}），
 *       报备在平台上不一定查得到，标「结果不明」让人核对，不自动重交；</li>
 *   <li>叫停只停到手上这一步，再开始就从停下的那条报备接着跑；</li>
 *   <li>同一个人在一个页面上同时只跑一批，每个页面留最近 {@value #KEEP} 次。</li>
 * </ul>
 */
@Slf4j
@Service
public class ReportRunService {

    /** 页面名；提醒的标题以它开头，页面据此决定点了去哪 */
    static final Map<String, String> LABELS = Map.of(CASES, "报备用例批量", ADD, "新增报备");
    static final int KEEP = 10;
    static final int MAX_SOURCES = 500;
    static final int MAX_DETAILS = 5000;
    static final int MAX_FILE_BYTES = 5 * 1024 * 1024;
    /** 新增报备一次最多报几条 */
    static final int MAX_COUNT = 200;
    /** 连着这么多次同一种平台问题就停：后面的多半也一样，别白建一堆派不出去的单 */
    static final int STREAK_LIMIT = 3;
    /** 取消时几单一起 */
    private static final int CANCEL_LANES = 4;
    /** 后端关闭时等手上这一步做完；docker 只给 10 秒 */
    private static final long LEAVE_WAIT_MS = 7_000;
    /** 后台记录里最多列几行 */
    private static final int LOG_LINES = 100;
    /** 后台记录里的工具名 */
    static final String TOOL_RUN = "report_run";
    static final String TOOL_CANCEL = "report_cancel";
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final ReportRunStore store;
    private final TrialOrder trials;
    private final ReportSteps steps;
    private final ObjectMapper mapper;
    private ActionLog actionLog = ActionLog.NOOP;
    /** 读写一次运行都要锁住它；后台在跑时只有它的线程改来源 */
    private final Map<String, ReportRun> runs = new ConcurrentHashMap<>();
    /** 「有没有别的在跑」和「开始」要一气呵成。先拿它再锁具体某次运行，不能反过来 */
    private final Object startLock = new Object();
    private volatile boolean leaving;
    private final ExecutorService pool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "report-run");
        t.setDaemon(true);
        return t;
    });

    public ReportRunService(ReportRunStore store, TrialOrder trials, ReportSteps steps, ObjectMapper mapper) {
        this.store = store;
        this.trials = trials;
        this.steps = steps;
        this.mapper = mapper;
    }

    @Autowired(required = false)
    void setActionLog(ActionLog actionLog) {
        this.actionLog = actionLog;
    }

    // ── 查 ──────────────────────────────────────────────────────

    /** 最近几次，新的在前。新增报备一次只有一单，连内容一起回；批量的只回概要 */
    public List<Map<String, Object>> list(String owner, String kind) {
        requireKind(kind);
        List<Map<String, Object>> out = new ArrayList<>();
        for (ReportRun saved : store.list(owner, kind)) {
            ReportRun r = runs.computeIfAbsent(saved.getId(), k -> saved);
            out.add(ADD.equals(kind) ? view(r, null) : summary(r));
        }
        return out;
    }

    /** {@code since}：手上的版本，只回之后变过的来源 */
    public Map<String, Object> view(String owner, String id, Long since) {
        return view(mine(owner, id), since);
    }

    private Map<String, Object> view(ReportRun r, Long since) {
        synchronized (r) {
            Map<String, Object> out = summary(r);
            List<JsonNode> changed = new ArrayList<>();
            for (Source s : r.getSources()) if (since == null || s.getRev() > since) changed.add(mapper.valueToTree(s));
            out.put("sources", changed);
            return out;
        }
    }

    private Map<String, Object> summary(ReportRun r) {
        synchronized (r) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", r.getId());
            out.put("kind", r.getKind());
            out.put("fileName", r.getFileName());
            out.put("createdAt", r.getCreatedAt());
            out.put("rescueOrgId", r.getRescueOrgId());
            out.put("syncPlatform", r.isSyncPlatform());
            out.put("rev", r.getRev());
            out.put("job", r.getJob() == null ? null : mapper.valueToTree(r.getJob()));
            out.put("total", r.getSources().size());
            out.put("created", r.getSources().stream().filter(s -> !s.getCaseId().isEmpty()).count());
            return out;
        }
    }

    /** 上传的原表 */
    public byte[] file(String owner, String id) {
        byte[] file = store.file(mine(owner, id).getId());
        if (file == null) throw new IllegalStateException("这次运行没有表格");
        return file;
    }

    private ReportRun mine(String owner, String id) {
        ReportRun r = runs.computeIfAbsent(id, store::load);
        if (r == null || !owner.equals(r.getOwner())) throw new IllegalArgumentException("没有这次记录，可能已经清掉了，刷新页面看看");
        return r;
    }

    // ── 新建 / 开始 / 停 ────────────────────────────────────────

    /** 报备用例批量：存下表格和解析出来的用例，等着开始 */
    public Map<String, Object> upload(String owner, String fileName, byte[] file, List<Source> sources) {
        require(file != null && file.length > 0, "没有收到表格");
        require(file.length <= MAX_FILE_BYTES, "表格太大，最多 " + MAX_FILE_BYTES / 1024 / 1024 + " MB");
        require(sources != null && !sources.isEmpty(), "表里没有来源");
        require(sources.size() <= MAX_SOURCES, "来源太多，一张表最多 " + MAX_SOURCES + " 个");
        require(sources.stream().mapToInt(s -> s.getDetails().size()).sum() <= MAX_DETAILS, "报备用例太多，一张表最多 " + MAX_DETAILS + " 条");
        ReportRun r = blank(owner, CASES);
        r.setFileName(cut(fileName, 200));
        for (Source in : sources) r.getSources().add(clean(in, r.getSources().size()));
        synchronized (startLock) {
            store.create(r, file);
            runs.put(r.getId(), r);
            prune(r);
        }
        return view(r, null);
    }

    public record AddRequest(Integer orgId, String orgName, Integer rescueOrgId, Integer count, String remark, List<Pick> picks) {
    }

    /** 新增报备：建一单、报几条，立刻开始 */
    public Map<String, Object> add(String owner, AddRequest q) {
        require(q.orgId() != null && q.orgId() > 0, "来源编号要是正整数");
        require(q.rescueOrgId() != null && q.rescueOrgId() > 0, "救援机构ID 要是正整数");
        require(q.count() != null && q.count() >= 1 && q.count() <= MAX_COUNT, "生成条数要在 1~" + MAX_COUNT + " 之间");
        ReportRun r = blank(owner, ADD);
        r.setRescueOrgId(q.rescueOrgId());
        r.setCount(q.count());
        r.setRemark(cut(q.remark(), 200));
        if (q.picks() != null) {
            require(q.picks().size() <= MAX_COUNT, "场景最多选 " + MAX_COUNT + " 个");
            for (Pick p : q.picks()) r.getPicks().add(new Pick(cut(p.first(), 200), cut(p.scene(), 200), cut(p.typeDesc(), 50)));
        }
        Source s = new Source();
        s.setOrgId(q.orgId());
        s.setOrgName(cut(q.orgName(), 200));
        r.getSources().add(s);
        synchronized (startLock) {
            requireIdle(owner, ADD);
            r.setJob(job(Job.RUN, 1));
            store.create(r, null);
            runs.put(r.getId(), r);
            prune(r);
            pool.submit(() -> work(r, false));
        }
        return view(r, null);
    }

    /**
     * 开始，或从停下的地方接着跑。
     *
     * @param retryFailed 建单失败的来源也再试一次
     */
    public Map<String, Object> start(String owner, String id, Integer rescueOrgId, Boolean syncPlatform, boolean retryFailed) {
        require(rescueOrgId != null && rescueOrgId > 0, "救援机构ID 要是正整数");
        ReportRun r = mine(owner, id);
        synchronized (startLock) {
            requireIdle(owner, r.getKind());
            synchronized (r) {
                if (r.active()) throw new IllegalStateException("正在取消这批测试单，等它做完再开始");
                for (Source s : r.getSources()) {
                    if (retryFailed && FAIL.equals(s.getState()) && s.getCaseId().isEmpty()) {
                        s.setState(PENDING);
                        s.setCreateResult("");
                        changed(r, s);
                    }
                }
                int n = (int) r.getSources().stream().filter(ReportRunService::runnable).count();
                if (n == 0) throw new IllegalStateException("没有要跑的来源了");
                r.setRescueOrgId(rescueOrgId);
                r.setSyncPlatform(!Boolean.FALSE.equals(syncPlatform));
                begin(r, Job.RUN, n);
            }
        }
        return view(r, null);
    }

    /** 手上这一步做完就停，剩下的留着 */
    public Map<String, Object> stop(String owner, String id) {
        ReportRun r = mine(owner, id);
        synchronized (r) {
            if (r.active()) {
                r.getJob().setStop(true);
                r.bump();
                saveQuietly(r);
            }
        }
        return view(r, null);
    }

    /** 把这批测试单在平台上取消掉 */
    public Map<String, Object> cancelOrders(String owner, String id) {
        ReportRun r = mine(owner, id);
        synchronized (startLock) {
            synchronized (r) {
                if (r.active()) throw new IllegalStateException("这一批还在跑，先停掉再取消");
                int n = 0;
                for (Source s : r.getSources()) {
                    if (s.getCaseId().isEmpty() || OK.equals(s.getCancelState())) continue;
                    s.setCancelState(TODO);
                    s.setCancelResult("");
                    changed(r, s);
                    n++;
                }
                if (n == 0) throw new IllegalStateException("没有要取消的单");
                begin(r, Job.CANCEL, n);
            }
        }
        return view(r, null);
    }

    /** 先落库再开始：存不进去就不动平台，不然重启后不知道做到哪 */
    private void begin(ReportRun r, String type, int total) {
        Job old = r.getJob();
        r.setJob(job(type, total));
        r.getSources().forEach(s -> s.setHandled(false));
        r.bump();
        try {
            store.save(r);
        } catch (RuntimeException e) {
            r.setJob(old);
            throw new IllegalStateException("存不进数据库，没有开始：" + e.getMessage(), e);
        }
        pool.submit(() -> work(r, false));
        log.info("[report-run] {} {} {}：{} 个", r.getOwner(), r.getId(), type, total);
    }

    /** 还要跑的来源；单已经取消的不用再报 */
    private static boolean runnable(Source s) {
        return Set.of(PENDING, PART, RUNNING).contains(s.getState()) && !OK.equals(s.getCancelState());
    }

    private void requireIdle(String owner, String kind) {
        for (ReportRun r : runs.values()) {
            synchronized (r) {
                if (!r.active() || !Job.RUN.equals(r.getJob().getType()) || !owner.equals(r.getOwner()) || !kind.equals(r.getKind())) continue;
                throw new IllegalStateException(CASES.equals(kind)
                        ? "「" + r.getFileName() + "」还在跑，等它跑完或停掉再开始" : "上一次新增报备还没跑完，等它跑完或停掉再开始");
            }
        }
    }

    /** 只留最近几次；传了表一直没跑的，换一张就不要了 */
    private void prune(ReportRun latest) {
        int kept = 0;
        for (ReportRun saved : store.list(latest.getOwner(), latest.getKind())) {
            ReportRun r = runs.getOrDefault(saved.getId(), saved);
            boolean unused = r.getJob() == null && r != latest;
            if (r.active() || (!unused && kept < KEEP)) {
                kept++;
                continue;
            }
            store.delete(r.getId());
            runs.remove(r.getId());
        }
    }

    // ── 后台 ────────────────────────────────────────────────────

    private void work(ReportRun r, boolean resumed) {
        Job job = r.getJob();
        try {
            if (Job.CANCEL.equals(job.getType())) {
                cancelAll(r, job);
            } else {
                if (resumed) settle(r, job);
                runAll(r, job);
            }
        } catch (RuntimeException e) {
            log.error("[report-run] {} 中断", r.getId(), e);
            synchronized (r) {
                job.setMessage("中断：" + e.getMessage());
            }
        }
        if (leaving) return; // 库里还是「在跑」，启动后接着跑
        finish(r, job);
    }

    /** 连着出了几次同一种平台问题 */
    private static final class Streak {
        int unanswered;
        int undispatched;
        int unreachable;
    }

    private void runAll(ReportRun r, Job job) {
        Map<List<String>, Long> scenes = CASES.equals(r.getKind()) ? steps.sceneIndex() : Map.of();
        Streak streak = new Streak();
        for (Source s : r.getSources()) {
            synchronized (r) {
                if (leaving || job.isStop()) break;
                if (!runnable(s)) continue;
                String before = s.getState();
                s.setState(RUNNING);
                s.setHandled(true);
                changed(r, s);
                try {
                    store.save(r);
                } catch (RuntimeException e) {
                    s.setState(before);
                    throw e;
                }
            }
            String halt = runOne(r, job, s, scenes, streak);
            if (leaving) break;
            synchronized (r) {
                if (!PENDING.equals(s.getState())) job.setDone(job.getDone() + 1);
                if (halt != null) job.setMessage(halt);
                saveQuietly(r);
                if (halt != null) break;
            }
        }
    }

    /** 跑一个来源。返回非 null = 后面的也别跑了，原因给人看 */
    private String runOne(ReportRun r, Job job, Source s, Map<List<String>, Long> scenes, Streak streak) {
        if (s.getCaseId().isEmpty()) {
            String halt = create(r, job, s, streak);
            if (s.getCaseId().isEmpty()) return halt;
        }
        boolean toPlatform = toPlatform(r);
        if (s.getAssignedTo() == null) {
            String why = steps.assign(s.getCaseId(), r.getRescueOrgId());
            streak.undispatched = why == null ? 0 : streak.undispatched + 1;
            synchronized (r) {
                if (why == null) s.setAssignedTo(r.getRescueOrgId());
                s.setCreateResult(built(s) + (why == null ? "" : "，派单失败：" + why));
                changed(r, s);
                saveQuietly(r);
            }
            boolean enough = streak.undispatched >= STREAK_LIMIT;
            // 没派出去的单平台不收报备，留着下次接着跑；只在本系统模拟的不受影响
            if (why != null && (toPlatform || enough)) {
                settled(r, s);
                return enough ? "连续 " + streak.undispatched + " 单都派不出去（" + why + "），先停下，免得再建一堆没人接的单" : null;
            }
        }
        if (ADD.equals(r.getKind()) && s.getDetails().isEmpty() && !plan(r, s)) return null;
        for (Detail d : s.getDetails()) {
            if (!PENDING.equals(d.getState())) continue;
            synchronized (r) {
                if (leaving) return null;
                if (job.isStop()) break;
                d.setState(RUNNING);
                changed(r, s);
                try {
                    store.save(r);
                } catch (RuntimeException e) {
                    d.setState(PENDING);
                    throw e;
                }
            }
            ReportSteps.Reported got = steps.report(r, s, d, scenes);
            streak.unreachable = got.unreachable() ? streak.unreachable + 1 : 0;
            synchronized (r) {
                d.setState(got.state());
                d.setLocalResult(got.localResult());
                d.setPlatformResult(got.platformResult());
                changed(r, s);
                saveQuietly(r);
            }
            if (streak.unreachable >= STREAK_LIMIT) {
                settled(r, s);
                return "连续 " + streak.unreachable + " 条报备都没交上去（" + got.platformResult() + "），先停下";
            }
        }
        settled(r, s);
        return null;
    }

    /** 这个来源手上的事做完了：派出去了、报备都有结果算完成，否则算没跑完，下次接着来 */
    private void settled(ReportRun r, Source s) {
        synchronized (r) {
            boolean left = toPlatform(r) && s.getAssignedTo() == null || s.getDetails().stream().anyMatch(d -> PENDING.equals(d.getState()));
            s.setState(left ? PART : OK);
            changed(r, s);
        }
    }

    private static String built(Source s) {
        return "已建单（" + s.getWhat() + "）" + (s.getAssignedTo() == null ? "" : "，已派给 " + s.getAssignedTo());
    }

    /** 报备要不要真的交到平台；不交的只在本系统模拟 */
    private static boolean toPlatform(ReportRun r) {
        return ADD.equals(r.getKind()) || r.isSyncPlatform();
    }

    /** 新增报备：单建好了才知道是故障还是事故，这时才能定要报哪些场景。返回 false = 没有可报的 */
    private boolean plan(ReportRun r, Source s) {
        List<Detail> details = List.of();
        String why = null;
        try {
            details = steps.plan(r, s);
        } catch (RuntimeException e) {
            why = String.valueOf(e.getMessage());
        }
        synchronized (r) {
            s.setDetails(new ArrayList<>(details));
            s.setCreateResult(built(s));
            if (details.isEmpty()) {
                s.setState(why == null ? FAIL : PART);
                s.setCreateResult(built(s) + "；" + (why == null ? "平台上没有适用于该订单的报备场景，没报" : why));
            }
            changed(r, s);
            saveQuietly(r);
        }
        return !details.isEmpty();
    }

    // ── 建单 ────────────────────────────────────────────────────

    private String create(ReportRun r, Job job, Source s, Streak streak) {
        Trial t = s.getUnsure() == null ? null : trials.lookUp(s.getUnsure(), known(r), "上次提交没收到结果");
        // 上次那一单平台上确实没有，才重新建
        if (t == null || t.outcome().result() == Result.MISSING) t = tryOut(r, job, s);
        synchronized (r) {
            r.setAttempt(null);
            String halt = null;
            if (t.outcome() == null) back(s);
            else halt = created(s, t, streak);
            changed(r, s);
            saveQuietly(r);
            return halt;
        }
    }

    private Trial tryOut(ReportRun r, Job job, Source s) {
        int[] tried = {0};
        return trials.create(s, ReportSteps.REMARKS.get(r.getKind()), known(r), () -> leaving || stopping(r, job), a -> {
            synchronized (r) {
                store.saveAttempt(r.getId(), a);
                r.setAttempt(a);
                s.setUnsure(null);
                s.setCreateResult("正在建单：试 " + a.what() + "（第 " + ++tried[0] + " 次）");
                changed(r, s);
            }
        });
    }

    /** 建单的结果写到来源上。返回非 null = 是平台整个有问题，先别往下跑 */
    private String created(Source s, Trial t, Streak streak) {
        Outcome o = t.outcome();
        Attempt a = t.attempt();
        // 除了明确拒绝和没发出去的，单都可能已经在平台上了
        s.setUnsure(Set.of(Result.REFUSED, Result.NOT_SENT).contains(o.result()) || o.caseId() != null ? null : a);
        if (o.caseId() != null) {
            streak.unanswered = 0;
            s.setCaseId(o.caseId());
            s.setWhat(a.what());
            s.setRescueType(a.getRescueType());
            s.setCategoryName(a.getCategoryName());
            s.setVehNo(String.valueOf(a.getBody().get("vehNo")));
            s.setCreateResult(built(s));
            return null;
        }
        if (o.result() == Result.NOT_SENT) {
            back(s);
            return "平台连不上（" + o.message() + "），先停下，恢复后点「继续」";
        }
        s.setState(FAIL);
        s.setCreateResult("建单失败：" + o.message());
        if (o.result() == Result.SILENT) return "平台没有反应，先停下，恢复后点「继续」";
        streak.unanswered = o.result() == Result.MISSING || o.result() == Result.UNCLEAR ? streak.unanswered + 1 : 0;
        return streak.unanswered >= STREAK_LIMIT ? "连续 " + streak.unanswered + " 个来源都没收到平台的结果，先停下" : null;
    }

    /** 还没建成，放回待执行 */
    private static void back(Source s) {
        s.setState(PENDING);
        s.setCreateResult("");
    }

    private Set<String> known(ReportRun r) {
        synchronized (r) {
            Set<String> out = new HashSet<>();
            for (Source s : r.getSources()) if (!s.getCaseId().isEmpty()) out.add(s.getCaseId());
            return out;
        }
    }

    private static boolean stopping(ReportRun r, Job job) {
        synchronized (r) {
            return job.isStop();
        }
    }

    // ── 取消测试单 ──────────────────────────────────────────────

    private void cancelAll(ReportRun r, Job job) {
        Queue<Source> todo = new ConcurrentLinkedQueue<>(r.getSources().stream().filter(s -> TODO.equals(s.getCancelState())).toList());
        List<Future<?>> lanes = new ArrayList<>();
        for (int n = Math.min(CANCEL_LANES, todo.size()); n > 0; n--) lanes.add(pool.submit(() -> cancelSome(r, job, todo)));
        for (Future<?> lane : lanes) {
            try {
                lane.get();
            } catch (ExecutionException e) {
                throw new IllegalStateException(e.getCause().getMessage(), e.getCause());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private void cancelSome(ReportRun r, Job job, Queue<Source> todo) {
        Source s;
        while (!leaving && !stopping(r, job) && (s = todo.poll()) != null) {
            ReportSteps.Cancelled got = steps.cancel(s.getCaseId());
            synchronized (r) {
                s.setCancelState(got.state());
                s.setCancelResult(got.result());
                s.setHandled(true);
                job.setDone(job.getDone() + 1);
                changed(r, s);
                saveQuietly(r);
            }
        }
    }

    // ── 重启 / 收尾 ─────────────────────────────────────────────

    @EventListener(ApplicationReadyEvent.class)
    public void resume() {
        List<ReportRun> left;
        try {
            left = store.active();
        } catch (RuntimeException e) {
            log.warn("[report-run] 读没跑完的失败: {}", e.getMessage());
            return;
        }
        for (ReportRun saved : left) {
            ReportRun r = runs.computeIfAbsent(saved.getId(), k -> saved);
            if (!r.active()) continue;
            log.info("[report-run] {} 重启后接着跑（{} {}/{}）", r.getId(), r.getJob().getType(), r.getJob().getDone(), r.getJob().getTotal());
            pool.submit(() -> work(r, true));
        }
    }

    /** 重启前正做到一半的那一步，平台可能已经收到了：先弄清楚，再接着跑 */
    private void settle(ReportRun r, Job job) {
        Source s = r.getSources().stream().filter(x -> RUNNING.equals(x.getState())).findFirst().orElse(null);
        if (s == null) return;
        Attempt a = r.getAttempt();
        Trial t = s.getCaseId().isEmpty() && a != null && a.getSeq() == s.getSeq() 
                ? trials.lookUp(a, known(r), "提交时后端重启了") : null;
        synchronized (r) {
            r.setAttempt(null);
            if (t != null && t.outcome().result() != Result.MISSING) {
                String halt = created(s, t, new Streak());
                if (halt != null) {
                    job.setStop(true);
                    job.setMessage(halt);
                }
            }
            for (Detail d : s.getDetails()) if (RUNNING.equals(d.getState())) unclear(r, d);
            if (RUNNING.equals(s.getState())) putBack(s);
            else job.setDone(job.getDone() + 1); // 认不准建没建成，已经记成失败，不会再跑它
            changed(r, s);
            saveQuietly(r);
        }
    }

    /** 交到平台的那条查不出结果，不能自动重交；只在本系统模拟的重跑一次就行 */
    private static void unclear(ReportRun r, Detail d) {
        if (toPlatform(r)) {
            d.setState(FAIL);
            d.setPlatformResult("结果不明：提交时后端重启了，请到平台上核对这一条");
        } else {
            d.setState(PENDING);
        }
    }

    /** 手上的来源没做完：单建好了的算没跑完，没建成的放回待执行 */
    private static void putBack(Source s) {
        if (s.getCaseId().isEmpty()) back(s);
        else s.setState(PART);
    }

    private void finish(ReportRun r, Job job) {
        synchronized (r) {
            r.setAttempt(null);
            for (Source s : r.getSources()) {
                boolean left = RUNNING.equals(s.getState());
                if (left) {
                    for (Detail d : s.getDetails()) if (RUNNING.equals(d.getState())) unclear(r, d);
                    putBack(s);
                }
                if (TODO.equals(s.getCancelState())) {
                    s.setCancelState("");
                    left = true;
                }
                if (left) changed(r, s);
            }
            job.setFinishedAt(now());
            r.bump();
            saveQuietly(r);
            log.info("[report-run] {} {} 结束：{}/{}{}", r.getId(), job.getType(), job.getDone(), job.getTotal(),
                    job.getMessage() == null ? "" : " " + job.getMessage());
            record(r, job);
        }
    }

    /** 后端正常关闭时等手上这一步做完：平台已经收下的单和报备，单号和结果要记下来 */
    @PreDestroy
    void leave() {
        leaving = true;
        pool.shutdown();
        try {
            if (!pool.awaitTermination(LEAVE_WAIT_MS, TimeUnit.MILLISECONDS)) log.warn("[report-run] 关闭时还有一步没做完，启动后再核对");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ── 提醒 ────────────────────────────────────────────────────

    /** 记一条后台结果：右上角会弹提醒，AI助手的操作记录里也查得到。最后一行是一句话总结 */
    private void record(ReportRun r, Job job) {
        try {
            List<Source> mine = r.getSources().stream().filter(Source::isHandled).toList();
            boolean run = Job.RUN.equals(job.getType());
            List<String> lines = new ArrayList<>();
            for (Source s : mine) {
                String line = run ? runLine(s) : OK.equals(s.getCancelState()) ? null : "✗ " + s.getCaseId() + "：" + s.getCancelResult();
                if (line != null) lines.add(line);
            }
            if (lines.size() > LOG_LINES) {
                int more = lines.size() - LOG_LINES;
                lines = new ArrayList<>(lines.subList(0, LOG_LINES));
                lines.add("…另有 " + more + " 行，到页面上看");
            }
            int good = (int) mine.stream().filter(s -> run ? !s.getCaseId().isEmpty() : OK.equals(s.getCancelState())).count();
            boolean trouble = job.getMessage() != null || good < mine.size()
                    || run && mine.stream().flatMap(s -> s.getDetails().stream()).anyMatch(d -> FAIL.equals(d.getState()));
            String last = run ? runSummary(r, mine) : cancelSummary(mine);
            if (job.getMessage() != null) last += "。" + job.getMessage();
            lines.add(last);
            String status = good == 0 && !mine.isEmpty() ? "failed" : trouble ? "partial" : "done";
            String what = CASES.equals(r.getKind()) ? " " + job.getTotal() + (run ? " 个来源" : " 单")
                    : " " + who(r.getSources().get(0));
            PendingActions.Pending p = new PendingActions.Pending(UUID.randomUUID().toString(), r.getOwner(), run ? TOOL_RUN : TOOL_CANCEL,
                    new PendingActions.Proposal(LABELS.get(r.getKind()) + what + ActionLog.BACKGROUND_MARK + (run ? "报备）" : "取消测试单）"), last, () -> null),
                    Instant.now(), "{\"id\":\"" + r.getId() + "\"}");
            actionLog.proposed(p);
            actionLog.finished(p.id(), status, Map.of("done", lines), "failed".equals(status) ? last : null,
                    Duration.between(LocalDateTime.parse(job.getStartedAt(), TS), PlatformTime.now()).toMillis());
        } catch (RuntimeException e) {
            log.warn("[report-run] 记操作记录失败: {}", e.getMessage());
        }
    }

    private static String who(Source s) {
        return s.getOrgName().isEmpty() ? "来源 " + s.getOrgId() : s.getOrgName() + "（" + s.getOrgId() + "）";
    }

    private static String runLine(Source s) {
        String who = who(s);
        if (s.getCaseId().isEmpty()) return FAIL.equals(s.getState()) ? "✗ " + who + "：" + s.getCreateResult() : null;
        long good = s.getDetails().stream().filter(d -> OK.equals(d.getState())).count();
        return (good == s.getDetails().size() && s.getAssignedTo() != null ? "✓ " : "✗ ") + who + " 订单号 " + s.getCaseId() + " 报备 " + good + "/" + s.getDetails().size()
                + (s.getAssignedTo() != null ? "" : "，" + s.getCreateResult());
    }

    private static String runSummary(ReportRun r, List<Source> mine) {
        long built = mine.stream().filter(s -> !s.getCaseId().isEmpty()).count();
        long failed = mine.stream().filter(s -> FAIL.equals(s.getState()) && s.getCaseId().isEmpty()).count();
        List<Detail> all = mine.stream().filter(s -> !s.getCaseId().isEmpty()).flatMap(s -> s.getDetails().stream()).toList();
        long good = all.stream().filter(d -> OK.equals(d.getState())).count();
        long bad = all.stream().filter(d -> Set.of(FAIL, SKIP).contains(d.getState())).count();
        long left = r.getSources().stream().filter(ReportRunService::runnable).count();
        return "建单 " + built + " 个" + (failed > 0 ? "、失败 " + failed + " 个" : "") + "，报备成功 " + good + " 条"
                + (bad > 0 ? "、没成 " + bad + " 条" : "") + (left > 0 ? "，还剩 " + left + " 个来源没跑完" : "");
    }

    private static String cancelSummary(List<Source> mine) {
        long ok = mine.stream().filter(s -> OK.equals(s.getCancelState())).count();
        long skip = mine.stream().filter(s -> SKIP.equals(s.getCancelState())).count();
        long fail = mine.stream().filter(s -> FAIL.equals(s.getCancelState())).count();
        return "取消 " + ok + " 单" + (skip > 0 ? "，跳过 " + skip + " 单" : "") + (fail > 0 ? "，失败 " + fail + " 单" : "");
    }

    // ── 小工具 ──────────────────────────────────────────────────

    private static ReportRun blank(String owner, String kind) {
        ReportRun r = new ReportRun();
        r.setId(UUID.randomUUID().toString());
        r.setOwner(owner);
        r.setKind(kind);
        r.setCreatedAt(now());
        r.bump();
        return r;
    }

    private static Job job(String type, int total) {
        Job j = new Job();
        j.setType(type);
        j.setTotal(total);
        j.setStartedAt(now());
        return j;
    }

    /** 上传的来源只取表里读出来的那几项，状态由后端定 */
    private static Source clean(Source in, int seq) {
        require(in.getOrgId() > 0, "第 " + in.getRowNo() + " 行的来源编号不对");
        Source s = new Source();
        s.setSeq(seq);
        s.setRowNo(in.getRowNo());
        s.setOrgId(in.getOrgId());
        s.setOrgName(cut(in.getOrgName(), 200));
        s.setCaseId(cut(in.getCaseId(), 40));
        s.setCreateResult(cut(in.getCreateResult(), 2000));
        // 已经有订单号的不重跑，跑过一次的结果表可以再传上来接着跑
        s.setState(s.getCaseId().isEmpty() ? PENDING : SKIP);
        for (Detail x : in.getDetails()) {
            Detail d = new Detail();
            d.setRowNo(x.getRowNo());
            d.setFirst(cut(x.getFirst(), 200));
            d.setSecond(cut(x.getSecond(), 200));
            d.setScene(cut(x.getScene(), 200));
            d.setInputType(cut(x.getInputType(), 50));
            // 要重新跑的来源，表里上一次留下的报备结果不作数
            if (!s.getCaseId().isEmpty()) {
                d.setLocalResult(cut(x.getLocalResult(), 2000));
                d.setPlatformResult(cut(x.getPlatformResult(), 2000));
            }
            s.getDetails().add(d);
        }
        return s;
    }

    private static void changed(ReportRun r, Source s) {
        s.setRev(r.bump());
    }

    /** 记进度：写不进去只打日志，内存里是对的，下一步还会再写 */
    private void saveQuietly(ReportRun r) {
        try {
            store.save(r);
        } catch (RuntimeException e) {
            log.warn("[report-run] {} 进度写库失败: {}", r.getId(), e.getMessage());
        }
    }

    private static void requireKind(String kind) {
        require(kind != null && LABELS.containsKey(kind), "没有这个页面：" + kind);
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }

    private static String cut(String v, int max) {
        String s = v == null ? "" : v.trim();
        return s.length() > max ? s.substring(0, max) : s;
    }

    private static String now() {
        return PlatformTime.now().format(TS);
    }
}
