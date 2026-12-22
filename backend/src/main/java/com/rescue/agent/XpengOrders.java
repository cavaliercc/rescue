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
 * 和 SOS 平台 1 = 成功相反；成功回 0（2026-12-07 起实测），但回 0 不等于真的生效（变更项目回 0 却没生成新订单），
 * 所以下单后一律按 workId 回查（{@code queryCaseIdListByKey}）看平台生成了几张单。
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

    /** 一次最多下几张工单：每张失败最多要等 {@link #waitMs} 回查，再多页面会等超时 */
    static final int MAX_COUNT = 5;

    /** 同样项目的多张工单，各自随机地址 / 车主、各自的 workId */
    public record Batch(List<Plan> plans) {
        public String title() {
            return plans.get(0).title() + " × " + plans.size() + " 单";
        }

        public String summary() {
            Plan first = plans.get(0);
            StringBuilder sb = new StringBuilder();
            sb.append("用小鹏报案接口下 ").append(plans.size()).append(" 张工单（来源 小鹏汽车），逐张提交：")
                    .append("\n· 每张报案项目：").append(names(first.categories())).append("（rescueTypeList=").append(first.categories()).append("）")
                    .append("\n· 需要车衣：").append(Integer.valueOf(1).equals(first.body().get("isCarCover")) ? "是" : "否");
            for (int i = 0; i < plans.size(); i++) {
                Plan p = plans.get(i);
                sb.append("\n").append(i + 1).append(". workId ").append(p.workId()).append("：").append(p.body().get("vehNo"))
                        .append(" ").append(p.body().get("userName")).append(" ").append(p.body().get("userPhone"))
                        .append("，").append(p.body().get("rescueAddress")).append("，预期 ").append(p.expectedOrders()).append(" 张订单");
            }
            sb.append("\n合计预期 ").append(plans.stream().mapToInt(Plan::expectedOrders).sum())
                    .append(" 张订单；某张工单没成就停，后面的不再提交。订单删不掉，用完记得取消。");
            plans.stream().flatMap(p -> p.warnings().stream()).distinct().forEach(w -> sb.append("\n⚠ ").append(w));
            return sb.toString();
        }
    }

    public Batch planMany(Params p, int count) {
        if (count < 1 || count > MAX_COUNT) throw new IllegalArgumentException("小鹏报案一次最多 " + MAX_COUNT + " 单，至少 1 单（收到 " + count + "）");
        if (count > 1 && p.workId() != null && !p.workId().isBlank()) {
            throw new IllegalArgumentException("指定了 workId 就只能下 1 单；多单的 workId 自动生成");
        }
        String base = "test_" + PlatformTime.now().format(WORK_ID_FMT);
        List<Plan> plans = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            plans.add(plan(new Params(p.city(), p.categories(), base + "_" + i, p.carCover(), p.spreadKm())));
        }
        return new Batch(List.copyOf(plans));
    }

    /** 逐张提交；某张没成就停（多半是接口或报文头的问题，后面一样会失败），已经下好的单号照样回 */
    public Map<String, Object> runMany(Batch batch) {
        List<String> workIds = new ArrayList<>();
        List<String> caseIds = new ArrayList<>();
        List<String> done = new ArrayList<>();
        int n = batch.plans().size();
        for (int i = 0; i < n; i++) {
            Plan p = batch.plans().get(i);
            try {
                Result r = run(p);
                workIds.add(r.workId());
                caseIds.addAll(r.caseIds());
                done.add((i + 1) + ". " + String.join("；", r.done()));
            } catch (RuntimeException e) {
                done.add((i + 1) + ". workId " + p.workId() + " 失败：" + e.getMessage());
                if (i < n - 1) done.add("后面 " + (n - i - 1) + " 单没有提交");
                if (workIds.isEmpty()) throw new IllegalStateException(String.join("\n", done), e);
                break;
            }
        }
        done.add(0, "已下 " + workIds.size() + " / " + n + " 张小鹏工单，平台共生成 " + caseIds.size() + " 张订单：" + String.join("、", caseIds));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("workIds", workIds);
        out.put("caseIds", caseIds);
        out.put("done", done);
        return out;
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
        // 撒点要落在这个地市里：广州市中心 10 km 内会撒到佛山，平台按非广州不拆单（2026-12-07 XP-05-013 实测）
        String cityKey = cityName.replaceAll("市$", "");
        AmapService.Geo outside = null;
        for (int attempt = 0; attempt < 8 && geo == null; attempt++) {
            AmapService.Point pt = amap.randomPoint(city.center(), Math.max(1, p.spreadKm()) * 1000);
            AmapService.Geo g = amap.regeoDetail(pt);
            if (g == null || g.adcode().isEmpty()) continue;
            if (!inCity(g, cityKey)) {
                outside = g;
                continue;
            }
            point = pt;
            geo = g;
        }
        if (geo == null) {
            throw new IllegalStateException(outside != null
                    ? "救援地址生成失败：撒的点都落在「" + cityName + "」外（如 " + outside.city() + "），把撒点半径调小再试"
                    : "救援地址生成失败：撒点范围内逆地理无结果，可以把撒点半径调小再试");
        }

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
        boolean guangzhou = inCity(geo, "广州");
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

    /** 逆地理的地市是不是 cityKey（直辖市的 city 可能为空，看省） */
    static boolean inCity(AmapService.Geo g, String cityKey) {
        String c = g.city() == null || g.city().isBlank() ? g.province() : g.city();
        return c != null && c.contains(cityKey);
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

    /**
     * 小鹏接口明确的失败码（2026-12-06 / 12-07 实测）：1 无效的key、3 订单不存在、99 参数校验（「[workId] 不能为空！」）。
     * 四个 cmd 成功都回 0；除这几个失败码外都按「已提交」处理，结果另靠回查平台订单确认。
     */
    static final java.util.Set<String> FAIL_CODES = java.util.Set.of("1", "3", "99");

    /** 接口返回：retCode / retMsg + 一句「[码] 原话」 */
    record Reply(String code, String msg, String text) {
        boolean failed() {
            return code == null || FAIL_CODES.contains(code);
        }
    }

    /** 发一个 cmd；网络错 / 返回解析不了都抛 */
    Reply send(String cmd, Map<String, Object> body, String what) {
        Object resp;
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            resp = rest.postForObject(url, new HttpEntity<>(request(cmd, body), headers), Object.class);
        } catch (RuntimeException e) {
            throw new IllegalStateException("调小鹏" + what + "接口失败：" + e.getMessage(), e);
        }
        String[] ret = retOf(resp);
        Reply r = ret == null ? new Reply(null, null, "返回解析不了：" + resp)
                : new Reply(ret[0], ret[1], "[" + ret[0] + "] " + ret[1]);
        log.info("[xpeng] {} workId={} → {}", cmd, body.get("workId"), r.text());
        return r;
    }

    /** 小鹏 workId；给的是 13 位订单号就查它所属的小鹏工单 */
    String resolveWorkId(String workIdOrCaseId) {
        String key = workIdOrCaseId == null ? "" : workIdOrCaseId.trim();
        if (key.isEmpty()) throw new IllegalArgumentException("要给小鹏 workId 或组里任一订单号");
        if (!key.matches("\\d{13}")) return key;
        Map<String, Object> o = OrderSimulation.unwrap(orders.queryOrder(key), "查订单");
        String workId = link.groupOf(o);
        if (workId.isEmpty()) throw new IllegalArgumentException("订单 " + key + " 不是小鹏的单或没有小鹏 workId");
        return workId;
    }

    /** 这一组现有的订单（按订单号排序）；查不到抛 */
    List<Map<String, Object>> requireGroup(String workId) {
        List<Map<String, Object>> group = new ArrayList<>(link.groupOrders(workId));
        if (group.isEmpty()) throw new IllegalStateException("按小鹏 workId " + workId + " 查不到订单");
        group.sort(java.util.Comparator.comparing(o -> Objects.toString(o.get("caseId"), "")));
        return group;
    }

    static String line(Map<String, Object> o) {
        return o.get("caseId") + " " + o.get("rescueCategoryName") + "（" + o.get("caseStatusName") + "）";
    }

    static boolean ended(Map<String, Object> o) {
        Integer st = XpengLink.intOrNull(o.get("caseStatus"));
        return st != null && (st == 36 || st == 38 || st == 40);
    }

    public Result run(Plan plan) {
        List<String> done = new ArrayList<>();
        String retText = send(CMD_ADD, plan.body(), "报案").text();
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

    // ── 变更项目 / 取消 / 催单 ──────────────────────────────────

    static final String CMD_UPDATE = "updateRescue";
    static final String CMD_CANCEL = "cancelRescue";
    static final String CMD_URGE = "insurerUrge";

    /**
     * 变更项目（{@code updateRescue}）：{@code rescueType} 报案项目 + {@code appendRescueType} 附加项目 + {@code rescueTypeList}
     * 全部项目（报案项目在前，必填），车辆 / 车主照这组原单；地址照原单，或换成 {@code newAddress}（改救援地址，项目可以不动）。
     * 不带 caseId（小鹏说可以去掉）。
     *
     * @param before      变更前这组的订单
     * @param added       按需求应新生成订单的项目（广州：新项目里这组还没有的，已取消的单不算有）
     * @param removed     这次没再报、但这组还有在途订单的项目：按需求不会自动取消，要客服人工取消
     */
    public record UpdatePlan(String workId, Map<String, Object> body, List<Map<String, Object>> before,
                             List<Integer> projects, List<Integer> added, List<Integer> removed, boolean guangzhou,
                             List<String> warnings, String oldAddress, String newAddress, boolean projectsChanged) {

        /** 兼容老调用：不改地址 */
        public UpdatePlan(String workId, Map<String, Object> body, List<Map<String, Object>> before, List<Integer> projects,
                          List<Integer> added, List<Integer> removed, boolean guangzhou, List<String> warnings) {
            this(workId, body, before, projects, added, removed, guangzhou, warnings, null, null, true);
        }

        public boolean addressChanged() {
            return newAddress != null;
        }

        public String title() {
            if (addressChanged() && !projectsChanged) return "小鹏变更救援地址 " + workId;
            return addressChanged() ? "小鹏变更项目和救援地址 " + workId : "小鹏变更项目 " + workId;
        }

        public String summary() {
            StringBuilder sb = new StringBuilder("用小鹏变更接口（updateRescue）下发：\n· workId：").append(workId)
                    .append("\n· 报案项目：").append(names(List.of((Integer) body.get("rescueType"))))
                    .append("；附加项目：").append(((List<?>) body.get("appendRescueType")).isEmpty() ? "无"
                            : names((List<Integer>) body.get("appendRescueType")))
                    .append(projectsChanged ? "" : "（项目不变）");
            if (addressChanged()) {
                sb.append("\n· 救援地址：").append(oldAddress.isBlank() ? "（原单没有）" : oldAddress).append("\n    → ").append(newAddress)
                        .append("（").append(body.get("rescueAddrLon")).append(", ").append(body.get("rescueAddrLat")).append("）");
            }
            sb.append("\n· 这组现有 ").append(before.size()).append(" 张单：");
            for (Map<String, Object> o : before) sb.append("\n    ").append(line(o));
            if (guangzhou) {
                sb.append("\n· 预期：").append(added.isEmpty() ? "不新增订单" : "新增 " + added.size() + " 张（" + names(added) + "）")
                        .append("，原有订单不变");
                if (!removed.isEmpty()) sb.append("\n· 这次没再报 ").append(names(removed)).append("：按需求不会自动取消，要客服人工取消");
            } else {
                sb.append("\n· 不是广州：按需求不按项目新建订单，看平台按原逻辑怎么处理");
            }
            for (String w : warnings) sb.append("\n⚠ ").append(w);
            return sb.toString();
        }
    }

    public UpdatePlan planUpdate(String workIdOrCaseId, Integer mainProject, List<Integer> appendProjects) {
        return planUpdate(workIdOrCaseId, mainProject, appendProjects == null ? List.of() : appendProjects, null);
    }

    /**
     * @param appendProjects null = 附加项目不变（这组在途单里报案项目以外的项目）；[] = 去掉全部附加项目
     * @param newAddress     新的救援地址（高德地理编码成经纬度，优先在原单所在城市里找）；null = 地址不变
     */
    @SuppressWarnings("unchecked")
    public UpdatePlan planUpdate(String workIdOrCaseId, Integer mainProject, List<Integer> appendProjects, String newAddress) {
        requireHead();
        String workId = resolveWorkId(workIdOrCaseId);
        List<Map<String, Object>> before = requireGroup(workId);
        boolean keepProjects = mainProject == null && appendProjects == null;
        boolean changeAddress = newAddress != null && !newAddress.isBlank();
        if (keepProjects && !changeAddress) throw new IllegalArgumentException("要改什么？给出变更后的项目，或者新的救援地址");
        List<Integer> append = appendProjects;
        for (Integer c : append == null ? List.<Integer>of() : append) {
            if (c == null || !OrderMock.CATEGORIES.containsKey(c)) throw new IllegalArgumentException("不认识的救援项目编号 " + c);
        }
        if (mainProject != null && !OrderMock.CATEGORIES.containsKey(mainProject)) {
            throw new IllegalArgumentException("不认识的救援项目编号 " + mainProject);
        }
        // 没说报案项目就沿用最早那张单的项目（拆单时报案项目先生成）
        Integer main = mainProject != null ? mainProject : XpengLink.intOrNull(before.get(0).get("rescueCategory"));
        if (main == null) throw new IllegalStateException("取不到原来的报案项目，请说明报案项目");
        if (append == null) {
            // 附加项目不变：这组还在途的单里报案项目以外的项目；整组都已取消时按全部单算（照原样报，只改地址）
            boolean anyLive = before.stream().anyMatch(o -> !"40".equals(String.valueOf(o.get("caseStatus"))));
            Set<Integer> keep = new LinkedHashSet<>();
            for (Map<String, Object> o : before) {
                Integer c = XpengLink.intOrNull(o.get("rescueCategory"));
                if (anyLive && "40".equals(String.valueOf(o.get("caseStatus")))) continue;
                if (c != null && !c.equals(main)) keep.add(c);
            }
            append = List.copyOf(keep);
        }

        String firstCase = Objects.toString(before.get(0).get("caseId"), "");
        Map<String, Object> d = OrderSimulation.unwrap(orders.queryOrder(firstCase), "查订单");
        if (d == null) throw new IllegalStateException("平台上查不到订单 " + firstCase);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workId", workId);
        body.put("vehNo", OrderSimulation.str(d.get("vehNo")));
        body.put("vehIdentiNum", OrderSimulation.str(d.get("vehIdentiNo")));
        body.put("vehBrand", OrderSimulation.str(d.get("vehBrand")).isBlank() ? "小鹏" : OrderSimulation.str(d.get("vehBrand")));
        body.put("carKindCode", "A"); // 小鹏的车型码；平台详情里的 carKindCode 是平台自己的编码（客车 = 1），不能回填
        body.put("userName", OrderSimulation.str(d.get("userName")));
        body.put("userPhone", OrderSimulation.str(d.get("userPhone")));
        body.put("rescueType", main);
        body.put("appendRescueType", List.copyOf(append));
        // 2026-12-07 实测：不带 rescueTypeList 小鹏回「[99] rescueTypeList 不能为空」——和下单一样要全部项目（报案项目在前）
        body.put("rescueTypeList", concat(main, append));
        String oldAddress = OrderSimulation.str(d.get("rescueAddress"));
        List<String> warnings = new ArrayList<>();
        String finalAddress = null;
        if (changeAddress) {
            String cityHint = OrderSimulation.str(d.get("rescueCityName"));
            AmapService.Located at = amap.geocode(newAddress.trim(), cityHint);
            if (at == null || at.point() == null) throw new IllegalArgumentException("高德找不到地址「" + newAddress.trim() + "」，写详细一点（带区 / 路 / 门牌）");
            // 用户写的地址通常比高德的格式化地址更像真实报案，经纬度用高德的
            finalAddress = newAddress.trim();
            body.put("rescueAddrLon", at.point().lon());
            body.put("rescueAddrLat", at.point().lat());
            body.put("rescueAddress", finalAddress);
            String newCity = at.city() == null || at.city().isBlank() ? at.province() : at.city();
            if (!cityHint.isBlank() && newCity != null && !newCity.isBlank()
                    && !newCity.replaceAll("市$", "").equals(cityHint.replaceAll("市$", ""))) {
                warnings.add("新地址在" + newCity + "，原单在" + cityHint + "：跨城市改地址，平台可能按新城市重新派单或拒绝");
            }
            if (finalAddress.equals(oldAddress)) warnings.add("新地址和原单一样");
        } else {
            body.put("rescueAddrLon", OrderSimulation.str(d.get("rescueLon")));
            body.put("rescueAddrLat", OrderSimulation.str(d.get("rescueLat")));
            body.put("rescueAddress", oldAddress);
        }

        List<Integer> projects = new ArrayList<>(new LinkedHashSet<>(concat(main, append)));
        Set<Integer> live = new LinkedHashSet<>();
        Set<Integer> cancelled = new LinkedHashSet<>();
        for (Map<String, Object> o : before) {
            Integer c = XpengLink.intOrNull(o.get("rescueCategory"));
            if ("40".equals(String.valueOf(o.get("caseStatus")))) cancelled.add(c);
            else live.add(c);
        }
        // 只改地址（项目照原样报）：不按「新项目」算预期
        List<Integer> added = keepProjects ? List.of() : projects.stream().filter(c -> !live.contains(c)).toList();
        List<Integer> removed = keepProjects ? List.of() : live.stream().filter(c -> !projects.contains(c)).toList();
        boolean guangzhou = OrderSimulation.str(d.get("rescueCityName")).contains("广州");
        if (changeAddress) {
            Set<String> addrs = new LinkedHashSet<>();
            for (Map<String, Object> o : before) {
                if (ended(o)) continue;
                Map<String, Object> od = OrderSimulation.unwrap(orders.queryOrder(Objects.toString(o.get("caseId"), "")), "查订单");
                if (od != null) addrs.add(OrderSimulation.str(od.get("rescueAddress")));
            }
            if (addrs.size() > 1) warnings.add("这组在途单现在的救援地址不一致（" + String.join(" / ", addrs) + "），确认卡上的原地址取最早那张");
        }
        for (Integer c : added) {
            if (cancelled.contains(c) && !live.contains(c)) warnings.add(names(List.of(c)) + "在这组里有过已取消的单，是否再新建还没定（评审意见 Q5），按新建算");
        }
        if (before.stream().allMatch(XpengOrders::ended)) warnings.add("这组订单都已结束（完成 / 空驶 / 取消），平台可能不受理变更");
        boolean projectsChanged = !keepProjects && !(added.isEmpty() && removed.isEmpty());
        return new UpdatePlan(workId, body, List.copyOf(before), projects, added, removed, guangzhou, warnings,
                changeAddress ? oldAddress : null, finalAddress, projectsChanged);
    }

    private static List<Integer> concat(Integer main, List<Integer> append) {
        List<Integer> all = new ArrayList<>();
        all.add(main);
        all.addAll(append);
        return all;
    }

    public Result runUpdate(UpdatePlan plan) {
        String what = plan.addressChanged() && !plan.projectsChanged() ? "变更救援地址" : "变更项目";
        Reply r = send(CMD_UPDATE, plan.body(), what);
        if (r.failed()) throw new IllegalStateException("小鹏" + what + "被拒：" + r.text());
        requested.put(plan.workId(), plan.projects());
        int expected = plan.before().size() + (plan.guangzhou() ? plan.added().size() : 0);
        List<Map<String, Object>> after = awaitOrders(plan.workId(), expected);
        List<String> done = new ArrayList<>();
        done.add("小鹏" + what + "已提交（workId " + plan.workId() + "），接口回 " + r.text());

        Map<String, Map<String, Object>> was = new LinkedHashMap<>();
        for (Map<String, Object> o : plan.before()) was.put(Objects.toString(o.get("caseId"), ""), o);
        List<Map<String, Object>> fresh = new ArrayList<>();
        List<String> caseIds = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        for (Map<String, Object> o : after) {
            String id = Objects.toString(o.get("caseId"), "");
            caseIds.add(id);
            Map<String, Object> old = was.get(id);
            if (old == null) {
                fresh.add(o);
                done.add("新订单 " + line(o));
            } else if (!Objects.equals(String.valueOf(old.get("caseStatus")), String.valueOf(o.get("caseStatus")))) {
                done.add("原订单 " + id + " " + o.get("rescueCategoryName") + "：" + old.get("caseStatusName") + " → " + o.get("caseStatusName"));
                if ("40".equals(String.valueOf(o.get("caseStatus")))) {
                    problems.add("原订单 " + id + " 被自动取消了（需求：取消的项目只能客服人工取消）");
                }
            }
        }
        if (plan.guangzhou()) {
            List<Integer> got = new ArrayList<>();
            for (Map<String, Object> o : fresh) got.add(XpengLink.intOrNull(o.get("rescueCategory")));
            boolean ok = new TreeMap<>(count(got)).equals(new TreeMap<>(count(plan.added())));
            if (!ok) {
                problems.add("预期新增 " + (plan.added().isEmpty() ? "0 张" : plan.added().size() + " 张（" + names(plan.added()) + "）")
                        + "，实际新增 " + (fresh.isEmpty() ? "0 张" : fresh.size() + " 张（" + names(got) + "）"));
            }
        }
        if (problems.isEmpty()) {
            done.add("变更核对：✓ " + (fresh.isEmpty() ? "没有新增订单" : "新增 " + fresh.size() + " 张") + "，原有订单没被自动取消");
        } else {
            for (String p : problems) done.add("变更核对：✗ " + p);
        }
        if (!plan.removed().isEmpty()) {
            done.add("这次没再报的 " + names(plan.removed()) + " 按需求要客服人工取消（可用 cancel_order 取消那张单）");
        }
        if (plan.addressChanged()) done.addAll(checkAddress(after, plan.newAddress()));
        return new Result(plan.workId(), caseIds, done);
    }

    /** 改地址后逐单回查救援地址（平台可能异步同步，最多等 waitMs）；已结束的单不比 */
    List<String> checkAddress(List<Map<String, Object>> group, String want) {
        long deadline = System.currentTimeMillis() + waitMs;
        Map<String, String> now = new LinkedHashMap<>();
        while (true) {
            now.clear();
            for (Map<String, Object> o : group) {
                if (ended(o)) continue;
                String id = Objects.toString(o.get("caseId"), "");
                Map<String, Object> d = OrderSimulation.unwrap(orders.queryOrder(id), "查订单");
                now.put(id + " " + Objects.toString(o.get("rescueCategoryName"), ""), d == null ? "（查不到）" : OrderSimulation.str(d.get("rescueAddress")));
            }
            if (now.values().stream().allMatch(want::equals) || System.currentTimeMillis() >= deadline) break;
            sleep(pollMs);
        }
        List<String> out = new ArrayList<>();
        List<String> stale = new ArrayList<>();
        for (Map.Entry<String, String> e : now.entrySet()) if (!want.equals(e.getValue())) stale.add(e.getKey() + "：" + e.getValue());
        if (now.isEmpty()) out.add("地址核对：这组没有在途单，不核对");
        else if (stale.isEmpty()) out.add("地址核对：✓ " + now.size() + " 张在途单的救援地址都改成了「" + want + "」");
        else out.add("地址核对：✗ " + (waitMs / 1000) + " 秒后还有 " + stale.size() + " 张没改：" + String.join("；", stale));
        return out;
    }

    /** 整单取消（{@code cancelRescue}） */
    public record CancelPlan(String workId, String reason, List<Map<String, Object>> before) {
        public String title() {
            return "小鹏取消 " + workId;
        }

        public String summary() {
            StringBuilder sb = new StringBuilder("用小鹏取消接口取消整张工单：\n· workId：").append(workId)
                    .append("\n· 取消原因：").append(reason)
                    .append("\n· 这组 ").append(before.size()).append(" 张单：");
            for (Map<String, Object> o : before) sb.append("\n    ").append(line(o));
            long open = before.stream().filter(o -> !ended(o)).count();
            sb.append("\n· 预期：").append(open).append(" 张未结束的单都变成已取消");
            return sb.toString();
        }
    }

    public CancelPlan planCancel(String workIdOrCaseId, String reason) {
        requireHead();
        String workId = resolveWorkId(workIdOrCaseId);
        List<Map<String, Object>> before = requireGroup(workId);
        if (before.stream().allMatch(XpengOrders::ended)) {
            throw new IllegalStateException("小鹏工单 " + workId + " 的 " + before.size() + " 张单都已结束（完成 / 空驶 / 取消），不用再取消");
        }
        String r = reason == null || reason.isBlank() ? "1" : reason.trim();
        return new CancelPlan(workId, r, List.copyOf(before));
    }

    public Result runCancel(CancelPlan plan) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workId", plan.workId());
        body.put("cancelReason", plan.reason());
        Reply r = send(CMD_CANCEL, body, "取消");
        if (r.failed()) throw new IllegalStateException("小鹏取消被拒：" + r.text());
        List<String> done = new ArrayList<>();
        done.add("小鹏取消已提交（workId " + plan.workId() + "），接口回 " + r.text());
        List<Map<String, Object>> after = awaitAll(plan.workId(), o -> ended(o));
        List<String> caseIds = new ArrayList<>();
        List<String> open = new ArrayList<>();
        for (Map<String, Object> o : after) {
            caseIds.add(Objects.toString(o.get("caseId"), ""));
            done.add(line(o));
            if (!ended(o)) open.add(Objects.toString(o.get("caseId"), ""));
        }
        done.add(open.isEmpty() ? "取消核对：✓ 这组订单都已结束"
                : "取消核对：✗ " + (waitMs / 1000) + " 秒后还有 " + open.size() + " 张没取消：" + String.join("、", open));
        return new Result(plan.workId(), caseIds, done);
    }

    /** 回查直到每张单都满足条件或超时 */
    List<Map<String, Object>> awaitAll(String workId, java.util.function.Predicate<Map<String, Object>> ok) {
        long deadline = System.currentTimeMillis() + waitMs;
        List<Map<String, Object>> found = List.of();
        while (true) {
            try {
                found = link.groupOrders(workId);
            } catch (RuntimeException e) {
                log.info("[xpeng] 回查 {} 失败，稍后再试: {}", workId, e.getMessage());
            }
            if ((!found.isEmpty() && found.stream().allMatch(ok)) || System.currentTimeMillis() >= deadline) return found;
            sleep(pollMs);
        }
    }

    /** 催单（{@code insurerUrge}），不带 caseId */
    public record UrgePlan(String workId, String content, List<Map<String, Object>> group) {
        public String title() {
            return "小鹏催单 " + workId;
        }

        public String summary() {
            StringBuilder sb = new StringBuilder("用小鹏催单接口催单：\n· workId：").append(workId)
                    .append("\n· 催单内容：").append(content)
                    .append("\n· 这组 ").append(group.size()).append(" 张单：");
            for (Map<String, Object> o : group) sb.append("\n    ").append(line(o));
            return sb.toString();
        }
    }

    public UrgePlan planUrge(String workIdOrCaseId, String content) {
        requireHead();
        String workId = resolveWorkId(workIdOrCaseId);
        List<Map<String, Object>> group = requireGroup(workId);
        if (group.stream().allMatch(XpengOrders::ended)) {
            throw new IllegalStateException("小鹏工单 " + workId + " 的单都已结束，不用催");
        }
        String c = content == null || content.isBlank() ? "请尽快安排救援" : content.trim();
        if (c.length() > 200) throw new IllegalArgumentException("催单内容最长 200 字");
        return new UrgePlan(workId, c, List.copyOf(group));
    }

    public Result runUrge(UrgePlan plan) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workId", plan.workId());
        body.put("liaisonContent", plan.content());
        Reply r = send(CMD_URGE, body, "催单");
        if (r.failed()) throw new IllegalStateException("小鹏催单被拒：" + r.text());
        List<String> caseIds = plan.group().stream().map(o -> Objects.toString(o.get("caseId"), "")).toList();
        return new Result(plan.workId(), caseIds, List.of(
                "小鹏催单已提交（workId " + plan.workId() + "，内容「" + plan.content() + "」），接口回 " + r.text(),
                "催单在平台上落到哪张单、怎么展示还没核对过，去订单详情看一下"));
    }

    private void requireHead() {
        if (!head.configured()) {
            throw new IllegalStateException("没配小鹏接口的报文头（.env 的 XPENG_USERID / XPENG_SEQNO / XPENG_FLOWINTIME / XPENG_TOKEN）");
        }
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
        String workId = resolveWorkId(workIdOrCaseId);
        List<Map<String, Object>> group = requireGroup(workId);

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
