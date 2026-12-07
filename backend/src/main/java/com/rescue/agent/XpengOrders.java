package com.rescue.agent;

import com.rescue.controller.ExternalOrderController;
import com.rescue.service.AmapService;
import com.rescue.service.TaskService;
import com.rescue.service.XpengLink;
import com.rescue.util.PlatformTime;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 小鹏多项目拆单（广州）的测试工具：用小鹏的报案接口下单（{@code xpeng_create}），按小鹏 workId 核对这一组订单
 * （{@code xpeng_check}：拆单、派单、同技师签收 / 到达联动）。同组并行模拟、联动探测在 {@link OrderSimulation} /
 * {@link XpengLink}。
 * <p>
 * 报案接口 {@code POST /api/order/appApi/insurer/xiaopeng}，报文 {@code {head:{cmd,seqno,flowintime,userid,token}, body}}。
 * head 的 token 和 seqno / flowintime 绑定（2026-12-06 实测：换 seqno 回「无效的key！」，原样用样例的 head 能过、测试环境不看时间），
 * 签名算法没拿到之前整套 head 走配置（{@code external.xpeng.*}）。<b>这个接口 retCode=1 是失败</b>（「无效的key！」），
 * 和 SOS 平台 1 = 成功相反；成功码还没见过，所以下单后一律按 workId 回查（{@code queryCaseIdListByKey}）看平台生成了几张单。
 * 订单详情里的 {@code workId} 就是小鹏工单号（2612032700003 实测），按它查得到同组全部订单。
 */
@Slf4j
@Component
public class XpengOrders {

    static final String CMD_ADD = "addRescue";
    private static final String VIN_CHARS = "ABCDEFGHJKLMNPRSTUVWXYZ0123456789";
    private static final DateTimeFormatter WORK_ID_FMT = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");

    private final RestTemplate rest;
    private final ExternalOrderController orders;
    private final XpengLink link;
    private final TaskService taskService;
    private final AmapService amap;
    private final String url;
    private final Head head;
    private final Random random;
    /** 等平台生成订单：最长多久、多久查一次 */
    long waitMs = 30_000;
    long pollMs = 3_000;
    /** 本系统下过的单：workId → 报案项目（xpeng_check 拿来核对拆单；只在内存） */
    private final Map<String, List<Integer>> requested = new ConcurrentHashMap<>();

    /** 报文 head 里除 cmd 外的固定部分 */
    record Head(String userid, String seqno, String flowintime, String token) {
        boolean configured() {
            return !userid.isBlank() && !seqno.isBlank() && !flowintime.isBlank() && !token.isBlank();
        }
    }

    @Autowired
    public XpengOrders(@Qualifier("restTemplate") RestTemplate rest, ExternalOrderController orders, XpengLink link,
                       TaskService taskService, AmapService amap,
                       @Value("${external.rescue.base-url:https://sos.jsecode.com}") String baseUrl,
                       @Value("${external.xpeng.path:/api/order/appApi/insurer/xiaopeng}") String path,
                       @Value("${external.xpeng.userid:}") String userid,
                       @Value("${external.xpeng.seqno:}") String seqno,
                       @Value("${external.xpeng.flowintime:}") String flowintime,
                       @Value("${external.xpeng.token:}") String token) {
        this(rest, orders, link, taskService, amap, baseUrl + path,
                new Head(trim(userid), trim(seqno), trim(flowintime), trim(token)), new Random());
    }

    XpengOrders(RestTemplate rest, ExternalOrderController orders, XpengLink link, TaskService taskService,
                AmapService amap, String url, Head head, Random random) {
        this.rest = rest;
        this.orders = orders;
        this.link = link;
        this.taskService = taskService;
        this.amap = amap;
        this.url = url;
        this.head = head;
        this.random = random;
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }

    // ── 下单 ────────────────────────────────────────────────────

    public record Params(String city, List<Integer> categories, String workId, boolean carCover, double spreadKm) {
    }

    public record Plan(String workId, String cityName, List<Integer> categories, Map<String, Object> body,
                       int expectedOrders, List<String> warnings) {

        public String title() {
            return "小鹏报案 " + cityName + " " + names(categories);
        }

        public String summary() {
            StringBuilder sb = new StringBuilder();
            sb.append("用小鹏报案接口下一单（来源 小鹏汽车）：\n· workId：").append(workId)
                    .append("\n· 报案项目：").append(names(categories)).append("（rescueTypeList=").append(categories).append("）")
                    .append("\n· ").append(body.get("vehNo")).append(" ").append(body.get("userName")).append(" ").append(body.get("userPhone"))
                    .append("，车架号 ").append(body.get("vehIdentiNum"))
                    .append("\n· 救援地址：").append(body.get("rescueAddress"))
                    .append("\n· 需要车衣：").append(Integer.valueOf(1).equals(body.get("isCarCover")) ? "是" : "否");
            sb.append("\n· 预期：").append(expectedOrders > 1
                    ? "平台按项目拆成 " + expectedOrders + " 张单（同一个 workId）"
                    : "平台生成 1 张单");
            sb.append("\n提交后按 workId 回查平台生成了几张单；订单删不掉，用完记得取消。");
            for (String w : warnings) sb.append("\n⚠ ").append(w);
            return sb.toString();
        }
    }

    public record Result(String workId, List<String> caseIds, List<String> done) {
    }

    static String names(List<Integer> categories) {
        List<String> out = new ArrayList<>();
        for (Integer c : categories) out.add(OrderMock.CATEGORIES.getOrDefault(c, String.valueOf(c)));
        return String.join(" + ", out);
    }

    public Plan plan(Params p) {
        if (!head.configured()) {
            throw new IllegalStateException("没配小鹏报案接口的报文头（.env 的 XPENG_USERID / XPENG_SEQNO / XPENG_FLOWINTIME / XPENG_TOKEN）");
        }
        if (!amap.configured()) throw new IllegalStateException("未配置高德 Web 服务 key（AMAP_SERVICE_KEY），生成不了地址");
        List<Integer> cats = p.categories() == null ? List.of() : p.categories();
        if (cats.isEmpty()) throw new IllegalArgumentException("要说报哪几个项目，如 拖车 + 搭电");
        if (cats.size() > 5) throw new IllegalArgumentException("一单最多 5 个项目（收到 " + cats.size() + " 个）");
        for (Integer c : cats) {
            if (c == null || !OrderMock.CATEGORIES.containsKey(c)) throw new IllegalArgumentException("不认识的救援项目编号 " + c);
        }
        String cityName = p.city() == null || p.city().isBlank() ? "广州" : p.city().trim();
        AmapService.City city = amap.district(cityName);
        if (city == null) throw new IllegalArgumentException("高德里找不到地市「" + cityName + "」");

        String workId = p.workId() == null || p.workId().isBlank()
                ? "test_" + PlatformTime.now().format(WORK_ID_FMT) : p.workId().trim();
        if (!workId.matches("[A-Za-z0-9_\\-]{1,64}")) throw new IllegalArgumentException("workId 只能是字母数字下划线横线，最长 64：" + workId);

        AmapService.Point point = null;
        AmapService.Geo geo = null;
        for (int attempt = 0; attempt < 4 && geo == null; attempt++) {
            point = amap.randomPoint(city.center(), Math.max(1, p.spreadKm()) * 1000);
            AmapService.Geo g = amap.regeoDetail(point);
            if (g != null && !g.adcode().isEmpty()) geo = g;
        }
        if (geo == null) throw new IllegalStateException("救援地址生成失败：撒点范围内逆地理无结果，可以把撒点半径调小再试");

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workId", workId);
        body.put("vehNo", OrderMock.randomPlate(OrderMock.platePrefixOf(geo.province(), geo.city()), random));
        body.put("vehIdentiNum", randomVin(random));
        body.put("vehBrand", "小鹏");
        body.put("carKindCode", "A");
        body.put("userName", OrderMock.randomName(random));
        body.put("userPhone", OrderMock.randomPhone(random));
        body.put("rescueTypeList", List.copyOf(cats));
        body.put("isCarCover", p.carCover() ? 1 : 0);
        body.put("rescueAddrLon", point.lon());
        body.put("rescueAddrLat", point.lat());
        body.put("rescueAddress", geo.address());

        List<String> warnings = new ArrayList<>();
        Set<Integer> distinct = new LinkedHashSet<>(cats);
        if (distinct.size() < cats.size()) warnings.add("项目有重复（测「报案项目与附加项目重复」），按需求应去重");
        boolean guangzhou = geo.city().contains("广州") || city.name().contains("广州");
        if (!guangzhou && distinct.size() > 1) warnings.add("不是广州：按需求不拆单，预期只生成 1 张单");
        for (Integer c : distinct) {
            String n = OrderMock.CATEGORIES.get(c);
            if (n.contains("+")) warnings.add("「" + n + "」是组合项目，平台是否再拆还没定（评审意见 Q2），按 1 个项目算");
        }
        if (cats.stream().anyMatch(OrderMock.CATEGORIES_NEED_DEST::contains)) {
            warnings.add("小鹏报案报文没有目的地字段，拖吊类单子模拟时会随机终点");
        }
        int expected = guangzhou ? distinct.size() : 1;
        return new Plan(workId, city.name(), List.copyOf(cats), body, expected, warnings);
    }

    static String randomVin(Random r) {
        StringBuilder sb = new StringBuilder("L");
        for (int i = 1; i < 17; i++) sb.append(VIN_CHARS.charAt(r.nextInt(VIN_CHARS.length())));
        return sb.toString();
    }

    Map<String, Object> request(String cmd, Map<String, Object> body) {
        Map<String, Object> h = new LinkedHashMap<>();
        h.put("cmd", cmd);
        h.put("seqno", head.seqno());
        h.put("flowintime", head.flowintime());
        h.put("userid", head.userid());
        h.put("token", head.token());
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("head", h);
        req.put("body", body);
        return req;
    }

    /** 接口回的 head.retCode / retMsg；解析不了回 null */
    @SuppressWarnings("unchecked")
    static String[] retOf(Object resp) {
        if (!(resp instanceof Map<?, ?> m) || !(m.get("head") instanceof Map<?, ?> h)) return null;
        return new String[]{Objects.toString(h.get("retCode"), ""), Objects.toString(h.get("retMsg"), "")};
    }

    public Result run(Plan plan) {
        List<String> done = new ArrayList<>();
        Object resp;
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            resp = rest.postForObject(url, new HttpEntity<>(request(CMD_ADD, plan.body()), headers), Object.class);
        } catch (RuntimeException e) {
            throw new IllegalStateException("调小鹏报案接口失败：" + e.getMessage(), e);
        }
        String[] ret = retOf(resp);
        String retText = ret == null ? "返回解析不了：" + resp : "[" + ret[0] + "] " + ret[1];
        log.info("[xpeng] addRescue workId={} → {}", plan.workId(), retText);
        requested.put(plan.workId(), plan.categories());

        List<Map<String, Object>> found = awaitOrders(plan.workId(), plan.expectedOrders());
        if (found.isEmpty()) {
            throw new IllegalStateException("小鹏报案没成：接口回 " + retText + "，" + (waitMs / 1000) + " 秒内按 workId " + plan.workId() + " 查不到订单");
        }
        done.add("小鹏报案已提交（workId " + plan.workId() + "），接口回 " + retText);
        List<String> caseIds = new ArrayList<>();
        for (Map<String, Object> o : found) {
            String id = Objects.toString(o.get("caseId"), "");
            caseIds.add(id);
            done.add("订单号 " + id + "：" + o.get("rescueCategoryName") + "，" + o.get("caseStatusName"));
        }
        done.add(splitVerdict(plan.categories(), plan.expectedOrders(), found));
        return new Result(plan.workId(), caseIds, done);
    }

    /** 按 workId 回查，直到够数或超时（够数后不再等）；查不到回空 */
    List<Map<String, Object>> awaitOrders(String workId, int expected) {
        long deadline = System.currentTimeMillis() + waitMs;
        List<Map<String, Object>> found = List.of();
        while (true) {
            try {
                found = link.groupOrders(workId);
            } catch (RuntimeException e) {
                log.info("[xpeng] 回查 {} 失败，稍后再试: {}", workId, e.getMessage());
            }
            if (found.size() >= expected || System.currentTimeMillis() >= deadline) return found;
            sleep(pollMs);
        }
    }

    /** 拆单核对：期望每个（去重后的）项目各一张单；不是广州期望 1 张 */
    static String splitVerdict(List<Integer> requestedCats, int expected, List<Map<String, Object>> found) {
        List<Integer> got = new ArrayList<>();
        for (Map<String, Object> o : found) got.add(XpengLink.intOrNull(o.get("rescueCategory")));
        String gotText = found.size() + " 张单（" + names(got) + "）";
        if (expected <= 1) {
            return found.size() == 1 ? "拆单核对：✓ 生成 1 张单，符合预期（不拆）" : "拆单核对：✗ 预期 1 张单，实际 " + gotText;
        }
        List<Integer> want = new ArrayList<>(new LinkedHashSet<>(requestedCats));
        boolean ok = found.size() == want.size() && new TreeMap<>(count(got)).equals(new TreeMap<>(count(want)));
        return ok ? "拆单核对：✓ 按项目拆成 " + gotText + "，符合预期"
                : "拆单核对：✗ 预期按项目拆成 " + want.size() + " 张（" + names(want) + "），实际 " + gotText;
    }

    private static Map<Integer, Integer> count(List<Integer> xs) {
        Map<Integer, Integer> m = new LinkedHashMap<>();
        for (Integer x : xs) m.merge(x == null ? -1 : x, 1, Integer::sum);
        return m;
    }

    // ── 核对一组 ────────────────────────────────────────────────

    /**
     * 按小鹏 workId（或组里任一订单号）核对这一组：拆单、各单派给哪家 / 哪位技师、同技师的单签收 / 到达是否一致、
     * 本系统模拟时记下的联动探测结果。
     *
     * @param expectCategories 期望的报案项目；null 用本系统下单时记下的（重启后就没了）
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> check(String workIdOrCaseId, List<Integer> expectCategories) {
        String key = workIdOrCaseId == null ? "" : workIdOrCaseId.trim();
        if (key.isEmpty()) throw new IllegalArgumentException("要给小鹏 workId 或组里任一订单号");
        String workId = key;
        if (key.matches("\\d{13}")) {
            Map<String, Object> o = OrderSimulation.unwrap(orders.queryOrder(key), "查订单");
            workId = link.groupOf(o);
            if (workId.isEmpty()) throw new IllegalArgumentException("订单 " + key + " 不是小鹏的单或没有小鹏 workId");
        }
        List<Map<String, Object>> group = link.groupOrders(workId);
        if (group.isEmpty()) throw new IllegalStateException("按小鹏 workId " + workId + " 查不到订单");

        List<Map<String, Object>> rows = new ArrayList<>();
        Map<String, List<Map<String, Object>>> byTech = new LinkedHashMap<>();
        String city = "";
        for (Map<String, Object> g : group) {
            String caseId = Objects.toString(g.get("caseId"), "");
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("caseId", caseId);
            row.put("rescueCategory", g.get("rescueCategory"));
            row.put("project", g.get("rescueCategoryName"));
            row.put("status", g.get("caseStatusName"));
            try {
                Map<String, Object> d = OrderSimulation.unwrap(orders.queryOrder(caseId), "查订单");
                if (d != null) {
                    if (city.isEmpty()) city = Objects.toString(d.get("rescueCityName"), "");
                    String org = Objects.toString(d.get("caseToOrgName"), "");
                    if (!org.isBlank()) row.put("rescueOrg", org + "（" + d.get("caseToOrgId") + "）");
                }
                Map<String, Object> t = link.currentTask(caseId);
                if (t != null) {
                    String jisId = Objects.toString(t.get("dispatchJisId"), "");
                    Integer st = XpengLink.intOrNull(t.get("taskStatus"));
                    row.put("tech", Objects.toString(t.get("dispatchJisName"), jisId));
                    row.put("taskStatus", st);
                    row.put("taskStatusName", taskStatusName(st));
                    if (!jisId.isBlank() && st != null && st != 38 && st != 40) {
                        byTech.computeIfAbsent(jisId, k -> new ArrayList<>()).add(row);
                    }
                }
            } catch (RuntimeException e) {
                row.put("error", e.getMessage());
            }
            String note = taskService.latestLinkNote(caseId);
            if (note != null && !note.isBlank()) row.put("linkNote", note);
            rows.add(row);
        }

        List<String> problems = new ArrayList<>();
        List<String> checks = new ArrayList<>();

        // 拆单
        List<Integer> want = expectCategories != null && !expectCategories.isEmpty() ? expectCategories : requested.get(workId);
        boolean guangzhou = city.contains("广州");
        if (want != null) {
            int expected = guangzhou ? new LinkedHashSet<>(want).size() : 1;
            String v = splitVerdict(want, expected, group);
            checks.add(v);
            if (v.contains("✗")) problems.add(v);
        } else {
            checks.add("拆单：共 " + group.size() + " 张单（不知道报了哪些项目，没核对；可传 expectCategories）");
        }

        // 派单
        List<String> dispatch = new ArrayList<>();
        Map<String, List<String>> byOrg = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            Object org = r.get("rescueOrg");
            dispatch.add(r.get("project") + " → " + (org == null ? "未派单" : org) + (r.get("tech") == null ? "" : "，技师 " + r.get("tech")));
            if (org != null) byOrg.computeIfAbsent(String.valueOf(org), k -> new ArrayList<>()).add(String.valueOf(r.get("project")));
        }
        String dispatchLine = "派单：" + String.join("；", dispatch);
        for (Map.Entry<String, List<String>> e : byOrg.entrySet()) {
            if (e.getValue().size() > 1) dispatchLine += "（" + String.join("、", e.getValue()) + " 派给了同一家 " + e.getKey() + "）";
        }
        checks.add(dispatchLine);

        // 联动：同一技师名下的几张单，签收 / 到达应该一致
        boolean anyPair = false;
        for (Map.Entry<String, List<Map<String, Object>>> e : byTech.entrySet()) {
            List<Map<String, Object>> mine = e.getValue();
            if (mine.size() < 2) continue;
            anyPair = true;
            String tech = String.valueOf(mine.get(0).get("tech"));
            String v = linkVerdict(tech, mine);
            checks.add(v);
            if (v.contains("✗")) problems.add(v);
        }
        if (!anyPair) checks.add("联动：没有同一技师名下的两张单，不用核对");
        for (Map<String, Object> r : rows) {
            Object note = r.get("linkNote");
            if (note != null && String.valueOf(note).contains("✗")) {
                problems.add(r.get("caseId") + " 模拟时发现：" + String.valueOf(note).lines()
                        .filter(l -> l.contains("✗")).findFirst().orElse(""));
            }
        }
        checks.add("结算合并提交：还没有查合并提交的接口，逐单用 query_cost 看核算状态");

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("workId", workId);
        if (!city.isEmpty()) out.put("city", city);
        out.put("verdict", problems.isEmpty() ? "正常" : "有问题");
        if (!problems.isEmpty()) out.put("problems", problems);
        out.put("checks", checks);
        out.put("orders", rows);
        return out;
    }

    /** 0 已调度 / 1 已签收 / 2 已到达 / 3 开始及以后（44 已结束也算） */
    static int level(Integer st) {
        if (st == null) return -1;
        if (st >= 33) return 3;
        if (st >= 32) return 2;
        if (st >= 30) return 1;
        return 0;
    }

    static String linkVerdict(String tech, List<Map<String, Object>> mine) {
        int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
        List<String> parts = new ArrayList<>();
        for (Map<String, Object> r : mine) {
            Integer st = (Integer) r.get("taskStatus");
            int lv = level(st);
            min = Math.min(min, lv);
            max = Math.max(max, lv);
            parts.add(r.get("caseId") + " " + r.get("project") + " " + taskStatusName(st));
        }
        String all = String.join("，", parts);
        if (max >= 1 && min == 0) return "联动（" + tech + "）：✗ 签收没联动——" + all;
        if (max >= 2 && min == 1) return "联动（" + tech + "）：✗ 到达没联动——" + all;
        return "联动（" + tech + "）：✓ 签收 / 到达一致——" + all;
    }

    static String taskStatusName(Integer st) {
        if (st == null) return "未知";
        return switch (st) {
            case 22 -> "已调度";
            case 30 -> "已签收";
            case 32 -> "已到达";
            case 38 -> "空驶";
            case 40 -> "已取消";
            case 44 -> "已结束";
            default -> st > 32 ? "已开始（" + st + "）" : String.valueOf(st);
        };
    }

    private static void sleep(long ms) {
        if (ms <= 0) return;
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
