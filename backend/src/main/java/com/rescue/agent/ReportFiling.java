package com.rescue.agent;

import com.rescue.controller.ExternalOrderController;
import com.rescue.service.ProblemReportRecordService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * AI助手报备：往平台提交一条<b>真实的</b>问题报备记录（{@code ProblemReportRecordService.submitWithRecord}，
 * 与「新增报备」页的 platform-submit 同一条路，不经本地场景、不写 report_record）。
 * <p>
 * {@link #plan} 只读：查单 → 订单必须已派给报备账号所属的救援公司（平台规则，否则回「订单已改派」）→
 * 在平台按「订单来源客户 + 服务类型」算好的场景树上找场景（精确名优先，其次唯一的包含匹配，多个就列候选让用户挑）→
 * 按该场景客户分支的录入类型把要提交的值定下来（没给就随机），全部写在确认卡上；{@link #run} 原样提交。
 * <p>
 * 一次报多条（{@link #planMany} / {@link #runMany}）：同一单列几个场景，或只给条数从适用场景里随机挑（与「新增报备」页一样，
 * 场景不够时洗牌轮流重复），合成一张确认卡；确认后逐条提交，某条失败不影响后面的。
 */
@Component
public class ReportFiling {

    private static final DateTimeFormatter BOOK = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final int MAX_LISTED = 15;
    /** 一次最多报几条 */
    static final int MAX_BATCH = 10;

    private final ExternalOrderController orders;
    private final ProblemReportRecordService reports;
    private final int supplierOrgId;
    private final Random random;

    @Autowired
    public ReportFiling(ExternalOrderController orders, ProblemReportRecordService reports,
                        @Value("${agent.simulate.rescue-org-id:1057}") int supplierOrgId) {
        this(orders, reports, supplierOrgId, new Random());
    }

    ReportFiling(ExternalOrderController orders, ProblemReportRecordService reports, int supplierOrgId, Random random) {
        this.orders = orders;
        this.reports = reports;
        this.supplierOrgId = supplierOrgId;
        this.random = random;
    }

    /** 用户给的东西：scene 可以是全名也可以是关键词；其余录入值都可省略（省略就随机，写在确认卡上） */
    public record Params(String caseId, String scene, String category, String remark, String bookTime,
                         Double amount, Double mile, String subType) {
    }

    public record Plan(String caseId, int companyId, int rescueType, ProblemReportRecordService.SceneOption scene,
                       String remark, String bookTime, Double amount, Double mile, Integer subType, String subTypeName,
                       String orderNote) {

        public String title() {
            return "报备 " + caseId + "：" + scene.sceneName();
        }

        public String summary() {
            List<String> lines = new ArrayList<>();
            lines.add("订单 " + caseId + "（" + orderNote + "）");
            lines.add("· 分类 / 场景：" + scene.categoryName() + " / " + scene.sceneName()
                    + "（客户分支「" + scene.branchName() + "」，录入类型：" + scene.typeDesc() + "）");
            if (scene.problemType() == 0) {
                lines.add("· 预约时间：" + bookTime);
            } else if (scene.problemType() > 0) {
                lines.add("· 补贴子类型：" + subTypeName + "，金额 " + fmt(amount) + " 元，预估里程 " + fmt(mile) + " km");
                lines.add("· 描述：" + remark);
            } else if (scene.problemType() == -1) {
                lines.add("· 报备内容：" + remark);
            } else {
                lines.add("· 这个场景无需录入内容");
            }
            lines.add(FOOTER);
            return String.join("\n", lines);
        }

        /** 多条报备确认卡上的一行：场景 + 要提交的值 */
        String brief() {
            String v = switch (Integer.signum(scene.problemType())) {
                case 0 -> "预约时间 " + bookTime;
                case 1 -> subTypeName + " " + fmt(amount) + " 元 / " + fmt(mile) + " km，描述：" + remark;
                default -> scene.problemType() == -1 ? "内容：" + remark : "无需录入";
            };
            return scene.categoryName() + " / " + scene.sceneName() + "（" + scene.typeDesc() + "）：" + v;
        }
    }

    private static final String FOOTER = "· 用救援公司账号提交到平台，会生成真实的报备记录（平台不支持删除）；系统回复 / 报备客户 / 客服介入按平台规则走";

    /** 同一单一次报多条：确认卡逐条列出 */
    public record Batch(List<Plan> plans) {
        public String title() {
            return "报备 " + plans.get(0).caseId() + "：" + plans.size() + " 条";
        }

        public String summary() {
            List<String> lines = new ArrayList<>();
            lines.add("订单 " + plans.get(0).caseId() + "（" + plans.get(0).orderNote() + "）");
            lines.add("· 共 " + plans.size() + " 条，按顺序逐条提交，某条失败不影响后面的：");
            for (int i = 0; i < plans.size(); i++) lines.add("  " + (i + 1) + ". " + plans.get(i).brief());
            if (plans.stream().map(pl -> pl.scene().sceneName()).distinct().count() < plans.size()) {
                lines.add("· ⚠ 有场景重复：同一单上重复的场景平台可能不落库");
            }
            lines.add(FOOTER);
            return String.join("\n", lines);
        }
    }

    private static String fmt(Double d) {
        if (d == null) return "";
        return d == Math.rint(d) ? String.valueOf(d.longValue()) : String.valueOf(Math.round(d * 100) / 100.0);
    }

    public Plan plan(Params p) {
        return plan(p, null);
    }

    /**
     * @param assignTo 随模拟一起报备时，模拟会先把还没派出去的单派给这家救援机构；不为空就按它判断「订单是不是报备账号所属公司的」
     */
    public Plan plan(Params p, Integer assignTo) {
        Target t = target(p.caseId(), assignTo);
        return planScene(t, pick(t.catalog().scenes(), p.scene(), p.category(), t.companyId(), t.type()), p);
    }

    /**
     * 一次报多条。{@code scenes} 给了就每个至少报一次（{@code count} 比它多才轮流补）；没给就从这单适用的场景
     * （可用 category 过滤）里随机挑 {@code count} 条。录入值（内容 / 预约时间 / 金额 …）每条共用，没给的每条各自随机。
     */
    public Batch planMany(Params p, List<String> scenes, int count) {
        List<String> names = scenes == null ? List.of() : scenes.stream().filter(n -> n != null && !n.isBlank()).toList();
        int n = Math.max(count, names.size());
        if (n < 1) throw new IllegalArgumentException("要说报哪些场景，或者报几条（随机挑场景）");
        if (n > MAX_BATCH) throw new IllegalArgumentException("一次最多报 " + MAX_BATCH + " 条，收到 " + n + " 条");
        Target t = target(p.caseId(), null);
        List<ProblemReportRecordService.SceneOption> picked = new ArrayList<>();
        for (String name : names) picked.add(pick(t.catalog().scenes(), name, p.category(), t.companyId(), t.type()));
        List<ProblemReportRecordService.SceneOption> pool = picked;
        if (names.isEmpty()) {
            String c = p.category() == null ? "" : p.category().trim();
            pool = t.catalog().scenes().stream()
                    .filter(s -> s.hasBranch() && (c.isEmpty() || s.categoryName().contains(c))).toList();
            if (pool.isEmpty()) {
                throw new IllegalStateException("客户 " + t.companyId() + "（" + typeName(t.type()) + "）没有"
                        + (c.isEmpty() ? "" : "「" + c + "」分类下") + "可报的场景");
            }
        }
        // 每轮洗一遍依次取，一轮用完再洗下一轮（同「新增报备」页的 fill）
        List<ProblemReportRecordService.SceneOption> items = new ArrayList<>(picked);
        while (items.size() < n) {
            List<ProblemReportRecordService.SceneOption> round = new ArrayList<>(pool);
            Collections.shuffle(round, random);
            items.addAll(round.subList(0, Math.min(round.size(), n - items.size())));
        }
        List<Plan> plans = new ArrayList<>();
        for (ProblemReportRecordService.SceneOption s : items) plans.add(planScene(t, s, p));
        return new Batch(plans);
    }

    /** 订单检查通过后的上下文：报备要的订单信息 + 平台场景清单 */
    private record Target(String caseId, int companyId, int type, String note, ProblemReportRecordService.Catalog catalog) {
    }

    private Target target(String rawCaseId, Integer assignTo) {
        String caseId = rawCaseId == null ? "" : rawCaseId.trim();
        if (!caseId.matches("\\d{6,20}")) throw new IllegalArgumentException("订单号格式不对：" + rawCaseId);
        Map<String, Object> order = OrderSimulation.unwrap(orders.queryOrder(caseId), "查订单");
        if (order == null) throw new IllegalStateException("平台上查不到订单 " + caseId);

        Integer companyId = OrderSimulation.intOrNull(order.get("caseFromOrgId"));
        if (companyId == null) throw new IllegalStateException("订单没有来源机构（caseFromOrgId），平台按它决定能报哪些场景");
        Integer rescueType = OrderSimulation.intOrNull(order.get("rescueType"));
        int type = rescueType == null ? 1 : rescueType;
        Integer toOrg = OrderSimulation.intOrNull(order.get("caseToOrgId"));
        if (assignTo != null) toOrg = assignTo; // 模拟会先派 / 改派给它
        String status = OrderSimulation.str(order.get("caseStatusName"));
        int code = OrderSimulation.statusOf(order);
        // 2026-11-30 实测：已完成的单提交报备平台回「[-1] 订单已结束，中止报备操作！」
        if (code == 36 || code == 38 || code == 40) {
            throw new IllegalStateException("订单 " + caseId + " 已是「" + status + "」，平台不收已结束订单的报备（「订单已结束，中止报备操作」）；"
                    + "报备要在救援过程中做，可以在模拟时带上过程中报备");
        }
        if (toOrg == null) {
            throw new IllegalStateException("订单 " + caseId + "（" + status + "）还没派给救援公司，平台不收报备（会回「订单已改派」）。"
                    + "先派单——跑一遍模拟会自动派给 " + supplierOrgId);
        }
        if (toOrg != supplierOrgId) {
            throw new IllegalStateException("订单 " + caseId + " 派给的是「" + OrderSimulation.str(order.get("caseToOrgName")) + "」（" + toOrg
                    + "），报备账号属于 " + supplierOrgId + "，平台只认订单所属救援公司的账号，报不了");
        }

        String note = status + "，" + OrderSimulation.str(order.get("rescueCategoryName")) + "，来源 "
                + OrderSimulation.str(order.get("caseFromOrgName")) + "（" + companyId + "），救援公司 " + toOrg;
        return new Target(caseId, companyId, type, note, reports.catalog(companyId, type));
    }

    /** 按场景的录入类型定要提交的值（没给就随机） */
    private Plan planScene(Target t, ProblemReportRecordService.SceneOption scene, Params p) {
        if (!scene.hasBranch()) {
            throw new IllegalStateException("平台场景「" + scene.sceneName() + "」下没有客户分支，规则不生效，报不了");
        }

        String remark = p.remark() == null || p.remark().isBlank() ? "【AI助手报备】" + scene.sceneName() : p.remark().trim();
        if (remark.length() > 200) remark = remark.substring(0, 200);
        String bookTime = null;
        Double amount = null, mile = null;
        Integer subType = null;
        String subTypeName = null;
        if (scene.problemType() == 0) {
            bookTime = bookTimeOf(p.bookTime());
        } else if (scene.problemType() > 0) {
            amount = p.amount() != null && p.amount() > 0 ? p.amount() : 50.0 + 50 * random.nextInt(6);
            mile = p.mile() != null && p.mile() > 0 ? p.mile() : 5.0 + random.nextInt(46);
            Map<Integer, String> subs = t.catalog().subTypes();
            subType = subTypeOf(p.subType(), subs);
            subTypeName = subs.getOrDefault(subType, String.valueOf(subType));
        }
        return new Plan(t.caseId(), t.companyId(), t.type(), scene, remark, bookTime, amount, mile, subType, subTypeName, t.note());
    }

    /** 精确名（可带分类）→ 唯一包含匹配；多个 / 没有就列候选，交给模型去问用户 */
    static ProblemReportRecordService.SceneOption pick(List<ProblemReportRecordService.SceneOption> scenes, String wanted,
                                                       String category, int companyId, int type) {
        if (scenes.isEmpty()) throw new IllegalStateException("平台上客户 " + companyId + "（" + typeName(type) + "）没有可报备的场景");
        String w = wanted == null ? "" : wanted.trim();
        String c = category == null ? "" : category.trim();
        if (w.isEmpty()) throw new IllegalArgumentException("要说报哪个场景。可选：\n" + listing(scenes));
        List<ProblemReportRecordService.SceneOption> exact = scenes.stream()
                .filter(s -> s.sceneName().equals(w) && (c.isEmpty() || s.categoryName().equals(c))).toList();
        if (exact.size() == 1) return exact.get(0);
        if (exact.size() > 1) {
            throw new IllegalArgumentException("「" + w + "」在多个分类下都有，指明分类：\n" + listing(exact));
        }
        String key = normalize(w);
        List<ProblemReportRecordService.SceneOption> fuzzy = scenes.stream()
                .filter(s -> (c.isEmpty() || s.categoryName().contains(c))
                        && (normalize(s.sceneName()).contains(key) || key.contains(normalize(s.sceneName()))))
                .toList();
        if (fuzzy.size() == 1) return fuzzy.get(0);
        if (fuzzy.size() > 1) throw new IllegalArgumentException("「" + w + "」匹配到多个场景，选一个：\n" + listing(fuzzy));
        // 用户说的是录入类型（「报一条预约时间」「报个补贴」）而不是场景名：列出这个类型的场景
        List<ProblemReportRecordService.SceneOption> byType = scenes.stream()
                .filter(s -> !s.typeDesc().isBlank() && (normalize(s.typeDesc()).contains(key) || key.contains(normalize(s.typeDesc()))))
                .toList();
        if (!byType.isEmpty()) {
            throw new IllegalArgumentException("没有叫「" + w + "」的场景；录入类型是「" + byType.get(0).typeDesc()
                    + "」的场景有（选一个）：\n" + listing(byType));
        }
        throw new IllegalArgumentException("客户 " + companyId + "（" + typeName(type) + "）的平台场景里没有「" + w + "」。可选：\n" + listing(scenes));
    }

    private static String normalize(String s) {
        return s.replaceAll("[\\s（）()【】\\[\\]、，,。.\\-—/]+", "");
    }

    private static String listing(List<ProblemReportRecordService.SceneOption> scenes) {
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (ProblemReportRecordService.SceneOption s : scenes) {
            if (n++ >= MAX_LISTED) {
                sb.append("…共 ").append(scenes.size()).append(" 个，用 list_platform_report_scenes 看全部");
                break;
            }
            sb.append("- ").append(s.categoryName()).append(" / ").append(s.sceneName())
                    .append("（").append(s.typeDesc()).append("）\n");
        }
        return sb.toString().stripTrailing();
    }

    private static String typeName(int type) {
        return type == 0 ? "事故" : "故障";
    }

    /** 接受 yyyy-MM-dd HH:mm[:ss]；没给就现在 +1~24h 的整 / 半点；给了但格式不对直接拒（别把用户说的时间悄悄换掉） */
    String bookTimeOf(String v) {
        if (v == null || v.isBlank()) {
            return com.rescue.util.PlatformTime.now().plusHours(1 + random.nextInt(24))
                    .withMinute(random.nextBoolean() ? 0 : 30).withSecond(0).withNano(0).format(BOOK);
        }
        String s = v.trim().replace('T', ' ').replace('/', '-');
        if (s.matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}")) s += ":00";
        if (!s.matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}")) {
            throw new IllegalArgumentException("预约时间要写成 yyyy-MM-dd HH:mm，收到「" + v + "」");
        }
        LocalDateTime t = LocalDateTime.parse(s, BOOK);
        if (t.isBefore(com.rescue.util.PlatformTime.now().minusMinutes(5))) throw new IllegalArgumentException("预约时间 " + s + " 已经过去了");
        return s;
    }

    /** 子类型可以给编号也可以给名称；没给随机一个 */
    Integer subTypeOf(String v, Map<Integer, String> subs) {
        if (v != null && !v.isBlank()) {
            String s = v.trim();
            try {
                int k = Integer.parseInt(s);
                if (subs.isEmpty() || subs.containsKey(k)) return k;
            } catch (NumberFormatException ignored) {
                // 按名称找
            }
            for (Map.Entry<Integer, String> e : subs.entrySet()) {
                if (e.getValue().equals(s) || e.getValue().contains(s)) return e.getKey();
            }
            throw new IllegalArgumentException("没有补贴子类型「" + v + "」，可选：" + subs.values());
        }
        if (subs.isEmpty()) return 3;
        List<Integer> keys = new ArrayList<>(subs.keySet());
        return keys.get(random.nextInt(keys.size()));
    }

    /** 随模拟在某一步自动报备时用：结果压成一句话（进度卡上显示），失败也不抛 */
    public String runText(Plan plan) {
        try {
            Object done = run(plan).get("done");
            return done instanceof List<?> l ? String.join("；", l.stream().map(String::valueOf).toList()) : String.valueOf(done);
        } catch (RuntimeException e) {
            return "报备失败：" + e.getMessage();
        }
    }

    /** 逐条提交，单条失败记下原因接着报；全失败才抛（页面显示「执行失败」） */
    public Map<String, Object> runMany(Batch batch) {
        return EachRun.run(batch.plans(), "条", pl -> pl.scene().sceneName(), this::run);
    }

    /** 原样提交确认卡上的值；平台拒了就抛，页面显示「执行失败」 */
    public Map<String, Object> run(Plan plan) {
        ProblemReportRecordService.Submission sub = new ProblemReportRecordService.Submission();
        sub.setCaseId(plan.caseId());
        sub.setCompanyId(plan.companyId());
        sub.setRescueType(plan.rescueType());
        sub.setFirstName(plan.scene().categoryName());
        sub.setSceneName(plan.scene().sceneName());
        sub.setScenePath(plan.scene().categoryName() + " / " + plan.scene().sceneName());
        sub.setRemark(plan.remark());
        if (plan.scene().problemType() == 0) sub.setInputValue(plan.bookTime());
        if (plan.scene().problemType() > 0) {
            sub.setInputValue(fmt(plan.amount()));
            sub.setMile(plan.mile());
            sub.setSubType(plan.subType());
        }
        ProblemReportRecordService.SubmitResult r = reports.submitWithRecord(sub);
        if (r.summary() == null || r.summary().startsWith("失败")) {
            throw new IllegalStateException(r.summary() == null ? "平台无响应" : r.summary());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        List<String> done = new ArrayList<>();
        done.add("平台" + r.summary());
        if (r.customerRecord() != null) {
            Object msg = r.customerRecord().get("sendMsg");
            Object st = r.customerRecord().get("sendStatusDesc");
            done.add("报备甲方：" + (st == null ? "" : st) + (msg == null ? "" : "「" + msg + "」"));
        }
        out.put("done", done);
        return out;
    }
}
