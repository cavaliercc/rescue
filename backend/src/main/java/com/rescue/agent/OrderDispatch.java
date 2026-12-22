package com.rescue.agent;

import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalOrderController;
import com.rescue.controller.PreDispatchController;
import com.rescue.controller.VehicleManageController;
import com.rescue.dto.ApiResponse;
import com.rescue.dto.rescue.DispatchTechnicianRequest;
import com.rescue.service.RescueCaseService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 派单 / 改派给救援公司 + 调度给技师，不跑模拟——平台上「人工派单」（{@code rms/agentAssign}）和
 * 「供应商人工调度」（{@code rms/supplierDispatch}）这两步，坐席令牌。一张确认卡做完用户说的那几步。
 * <p>
 * 技师不限于本系统的 hu / chen：按救援公司查监控中心里<b>在线且绑了技师的车</b>（{@code PreDispatchController.vehicles}，
 * 与平台接单页一致，要那家公司的调度账号），按姓名匹配，车一起带上。只有 hu / chen 之后能用 simulate_order 跑技师流程。
 * 调度的 {@code realRescueCategory} 一律是订单自己的救援项目（平台会用它覆盖订单项目）。
 */
@Component
public class OrderDispatch {

    private final ExternalOrderController orders;
    private final RescueCaseService rescueCases;
    private final ExternalAuthController auth;
    private final PreDispatchController preDispatch;
    private final VehicleManageController companies;
    private final OrderSimulation sim;
    private final OrderClosing closing;
    private final int defaultOrgId;

    public OrderDispatch(ExternalOrderController orders, RescueCaseService rescueCases, ExternalAuthController auth,
                         PreDispatchController preDispatch, VehicleManageController companies, OrderSimulation sim,
                         OrderClosing closing, @Value("${agent.simulate.rescue-org-id:1057}") int defaultOrgId) {
        this.orders = orders;
        this.rescueCases = rescueCases;
        this.auth = auth;
        this.preDispatch = preDispatch;
        this.companies = companies;
        this.sim = sim;
        this.closing = closing;
        this.defaultOrgId = defaultOrgId;
    }

    public record Company(int id, String name) {
    }

    public record Technician(String jisId, String name, String vehId, String vehNo) {
    }

    /**
     * simulatable：技师是本系统有 App 账号的（hu / chen）；别的技师也能 simulate_order，技师步骤由客服账号代点；
     * recallFrom：已调度给别的技师、要先撤回的那位（换技师），没有为 null
     */
    public record Plan(String caseId, String statusName, Company from, Company to, boolean assign, Technician tech,
                       String category, String categoryName, boolean simulatable, String recallFrom) {

        public String title() {
            return (tech == null ? "派单 " : "派单调度 ") + caseId;
        }

        public String summary() {
            List<String> lines = new ArrayList<>();
            lines.add("订单 " + caseId + "（" + statusName + "，" + categoryName + "）");
            if (recallFrom != null) {
                lines.add("· 换技师：先撤回 " + recallFrom + " 的救援任务（订单回到「供应商已签收」），再调度新技师");
            }
            if (assign) {
                lines.add(from == null ? "· 派单给救援公司 " + to.name() + "（" + to.id() + "）"
                        : "· 改派：从 " + from.name() + "（" + from.id() + "）改派给 " + to.name() + "（" + to.id() + "）");
            } else {
                lines.add("· 已派给 " + to.name() + "（" + to.id() + "），不再派单");
            }
            if (tech != null) {
                lines.add("· 调度技师 " + tech.name() + "（" + tech.jisId() + "），车辆 " + tech.vehNo() + "（" + tech.vehId()
                        + "），救援项目保持「" + categoryName + "」");
                lines.add("· 只派单调度、不启动模拟，订单停在「已调度」等技师签收"
                        + (simulatable ? "；之后可以说「模拟这单」跑技师流程" : "；之后也可以说「模拟这单」，" + tech.name() + " 没有 App 账号，签收 / 到达 / 开始 / 完成由客服账号代点"));
            } else {
                lines.add("· 只派单，不调度技师，订单停在「已派单，等待救援」");
            }
            return String.join("\n", lines);
        }

        /** 批量确认卡上的一行 */
        String brief() {
            return caseId + "（" + statusName + "，" + categoryName + "）："
                    + (recallFrom == null ? "" : "先撤回 " + recallFrom + "，")
                    + (!assign ? "已在 " + to.name() : (from == null ? "派给 " : "从 " + from.name() + " 改派给 ") + to.name() + "（" + to.id() + "）")
                    + (tech == null ? "" : "，调度 " + tech.name());
        }
    }

    /** 一次最多派几单 */
    static final int MAX_BATCH = 10;

    /** 多单派给同一家公司（/ 同一位技师）：预检没过的单列在 skipped（「单号：原因」），不进确认 */
    public record Batch(List<Plan> plans, List<String> skipped) {
        public String title() {
            return "批量派单 " + plans.size() + " 单";
        }

        public String summary() {
            List<String> lines = new ArrayList<>();
            lines.add("· 共 " + plans.size() + " 单，逐单派，某单失败不影响其它单：");
            for (int i = 0; i < plans.size(); i++) lines.add("  " + (i + 1) + ". " + plans.get(i).brief());
            if (plans.size() > 1 && plans.get(0).tech() != null) {
                lines.add("· ⚠ 同一位技师调度到多单：平台规定一位技师同时只能有一个执行中任务，之后只能一单一单跑");
            }
            if (!skipped.isEmpty()) {
                lines.add("· 跳过 " + skipped.size() + " 单：");
                for (String s : skipped) lines.add("  - " + s);
            }
            lines.add("· 只派单调度、不启动模拟");
            return String.join("\n", lines);
        }
    }

    public Batch planMany(List<String> caseIds, String company, String technician) {
        if (caseIds.size() > MAX_BATCH) throw new IllegalArgumentException("一次最多派 " + MAX_BATCH + " 单，收到 " + caseIds.size() + " 单");
        List<Plan> plans = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        for (String id : caseIds) {
            try {
                plans.add(plan(id, company, technician));
            } catch (RuntimeException e) {
                skipped.add(id + "：" + e.getMessage());
            }
        }
        if (plans.isEmpty()) throw new IllegalStateException("没有能派的单：\n" + String.join("\n", skipped));
        return new Batch(plans, skipped);
    }

    public Map<String, Object> runMany(Batch batch) {
        return EachRun.run(batch.plans(), "单", Plan::caseId, this::run);
    }

    // ── 预览 ────────────────────────────────────────────────────

    public Plan plan(String caseId, String company, String technician) {
        String id = caseId == null ? "" : caseId.trim();
        if (!id.matches("\\d{6,20}")) throw new IllegalArgumentException("订单号格式不对：" + caseId);
        Map<String, Object> order = OrderSimulation.unwrap(orders.queryOrder(id), "查订单");
        if (order == null) throw new IllegalStateException("平台上查不到订单 " + id);
        int status = OrderSimulation.statusOf(order);
        String statusName = OrderSimulation.str(order.get("caseStatusName"));
        // 已调度（22）又点了别的技师：先撤回当前任务再调度（撤回只能在技师到达前，见 OrderClosing）
        String recallFrom = null;
        if (status >= 22) {
            OrderClosing.RescueTask cur = status == 22 ? closing.currentTask(id) : null;
            if (cur == null || technician == null || technician.isBlank()) {
                throw new IllegalStateException("订单 " + id + " 已是「" + statusName + "」，已经调度过了"
                        + (status == 22 ? "；要换技师就说换给谁" : "，技师已在流程中，换不了；要重来先收回订单（retract_order），要结束用 empty_run"));
            }
            if (cur.taskStatus() >= 32) {
                throw new IllegalStateException("技师 " + cur.techName() + " 已经到达，平台不让撤回，换不了技师；要重来先收回订单（retract_order），要结束这单用 empty_run");
            }
            recallFrom = cur.techName();
        }
        Integer toOrgId = OrderSimulation.intOrNull(order.get("caseToOrgId"));
        Company current = toOrgId == null || status < 10 ? null : new Company(toOrgId, OrderSimulation.str(order.get("caseToOrgName")));

        Company target = company == null || company.isBlank()
                ? (current != null ? current : companyById(defaultOrgId))
                : resolveCompany(company.trim());
        boolean assign = current == null || current.id() != target.id();
        if (recallFrom != null && assign) {
            throw new IllegalStateException("订单 " + id + " 已由 " + current.name() + " 调度，只能在这家公司里换技师，改派不了公司");
        }
        if (assign && status >= 20) {
            throw new IllegalStateException("订单 " + id + " 已被 " + current.name() + " 签收（" + statusName + "），改派不了；"
                    + "可以先收回订单（retract_order，回到未派单）再派");
        }

        Technician tech = null;
        if (technician != null && !technician.isBlank()) {
            tech = pickTechnician(target, id, technician.trim());
        }
        if (recallFrom != null && tech != null && tech.name().equals(recallFrom)) {
            throw new IllegalStateException("订单 " + id + " 已经调度给 " + recallFrom + " 了");
        }
        if (!assign && tech == null) {
            throw new IllegalStateException("订单 " + id + " 已经派给 " + target.name() + " 了；要调度给技师请说是哪位");
        }
        String techJis = tech == null ? null : tech.jisId();
        boolean simulatable = techJis != null && OrderSimulation.TECHS.stream().anyMatch(k -> {
            try {
                OrderSimulation.Tech t = sim.techOf(k);
                return t != null && t.jisId().equals(techJis);
            } catch (RuntimeException e) {
                return false;
            }
        });
        return new Plan(id, statusName, assign ? current : null, target, assign, tech,
                OrderSimulation.str(order.get("rescueCategory")), OrderSimulation.str(order.get("rescueCategoryName")), simulatable,
                recallFrom);
    }

    /** 编号或名称（包含即可）；名称对上多家时列出来让用户挑 */
    Company resolveCompany(String key) {
        if (key.matches("\\d+")) return companyById(Integer.parseInt(key));
        List<Company> hits = searchCompanies(key);
        List<Company> exact = hits.stream().filter(c -> c.name().equals(key)).toList();
        if (exact.size() == 1) return exact.get(0);
        if (hits.size() == 1) return hits.get(0);
        if (hits.isEmpty()) throw new IllegalArgumentException("平台上找不到救援公司「" + key + "」");
        throw new IllegalArgumentException("「" + key + "」匹配到多家救援公司，选一家：" + hits.stream().limit(10)
                .map(c -> c.id() + " " + c.name()).toList());
    }

    private Company companyById(int orgId) {
        // 名单接口不按编号查，查不到名字也照样能派，只是显示编号
        return new Company(orgId, orgId == defaultOrgId ? "本系统救援公司" : "救援公司 " + orgId);
    }

    @SuppressWarnings("unchecked")
    private List<Company> searchCompanies(String name) {
        ApiResponse<Object> r = companies.companyList(new LinkedHashMap<>(Map.of("companyName", name)));
        if (r.getCode() != 200) throw new IllegalStateException("查救援公司失败：" + r.getMsg());
        List<Company> out = new ArrayList<>();
        for (Object o : RescueAgentTools.rowsOf(r.getData())) {
            if (!(o instanceof Map<?, ?> m)) continue;
            Integer cid = OrderSimulation.intOrNull(m.get("companyId") != null ? m.get("companyId") : m.get("id"));
            if (cid != null) out.add(new Company(cid, OrderSimulation.str(m.get("companyName"))));
        }
        return out;
    }

    /** 这家公司在线且绑了技师的车里按姓名找；本系统的 hu / chen 也可以用 key */
    Technician pickTechnician(Company company, String caseId, String wanted) {
        ApiResponse<List<Map<String, Object>>> r = preDispatch.vehicles(company.id(), caseId);
        if (r.getCode() != 200 || r.getData() == null) {
            throw new IllegalStateException("查不了 " + company.name() + " 的技师 / 车（" + r.getMsg() + "）——要有这家公司的调度账号"
                    + "（.env 的 EXTERNAL_RESCUE_SUPPLIER_*）");
        }
        String w = wanted;
        if (OrderSimulation.TECHS.contains(w.toLowerCase())) w = sim.techOf(w.toLowerCase()).name();
        List<Technician> all = new ArrayList<>();
        for (Map<String, Object> v : r.getData()) {
            all.add(new Technician(Objects.toString(v.get("jisId"), ""), Objects.toString(v.get("jisName"), ""),
                    Objects.toString(v.get("vehId"), ""), Objects.toString(v.get("vehNo"), "")));
        }
        String key = w;
        List<Technician> exact = all.stream().filter(t -> t.name().equals(key)).toList();
        if (exact.size() == 1) return exact.get(0);
        List<Technician> hits = all.stream().filter(t -> t.name().contains(key)).toList();
        if (hits.size() == 1) return hits.get(0);
        String names = all.isEmpty() ? "（现在没有在线且绑了技师的车）" : all.stream().map(Technician::name).distinct().toList().toString();
        throw new IllegalArgumentException(hits.isEmpty()
                ? company.name() + " 现在能调度的技师里没有「" + wanted + "」，可选：" + names
                : "「" + wanted + "」匹配到多位技师，说全名：" + hits.stream().map(Technician::name).toList());
    }

    // ── 执行 ────────────────────────────────────────────────────

    public Map<String, Object> run(Plan plan) {
        // 确认前订单可能被平台自动派走 / 别人调度了：重新预检，但锁定确认卡上的公司和技师
        Plan fresh = plan(plan.caseId(), String.valueOf(plan.to().id()), plan.tech() == null ? null : plan.tech().name());
        if (plan.tech() != null && !fresh.tech().jisId().equals(plan.tech().jisId())) {
            throw new IllegalStateException("技师匹配结果变了，请重新发起");
        }
        String token = auth.getCachedToken();
        List<String> done = new ArrayList<>();
        try {
            if (fresh.recallFrom() != null) {
                OrderClosing.Plan recall = closing.plan(OrderClosing.Kind.CANCEL_TASK, fresh.caseId(), null, null);
                closing.run(recall);
                done.add("已撤回 " + fresh.recallFrom() + " 的救援任务");
            }
            if (fresh.assign()) {
                rescueCases.agentAssign(fresh.caseId(), fresh.to().id(), token);
                done.add((fresh.from() == null ? "已派单给 " : "已从 " + fresh.from().name() + " 改派给 ") + fresh.to().name());
            }
            if (fresh.tech() != null) {
                DispatchTechnicianRequest d = new DispatchTechnicianRequest();
                d.setRescueJsId(fresh.tech().jisId());
                d.setRescueVehId(fresh.tech().vehId().isEmpty() ? null : Integer.valueOf(fresh.tech().vehId()));
                d.setRealRescueCategory(fresh.category());
                rescueCases.dispatchTechnician(fresh.caseId(), d, token);
                done.add("已调度技师 " + fresh.tech().name() + "（车 " + fresh.tech().vehNo() + "）");
            }
        } catch (RuntimeException e) {
            if (fresh.tech() != null) sim.noteBanned(fresh.tech().jisId(), e); // 之后自动挑人时跳过他
            String prefix = done.isEmpty() ? "" : "已完成：" + String.join("；", done) + "。";
            throw new IllegalStateException(prefix + "失败：" + e.getMessage(), e);
        }
        try {
            Map<String, Object> after = OrderSimulation.unwrap(orders.queryOrder(fresh.caseId()), "查订单");
            if (after != null) {
                done.add("平台现在是「" + OrderSimulation.str(after.get("caseStatusName")) + "」，救援公司 "
                        + OrderSimulation.str(after.get("caseToOrgName")) + "（" + after.get("caseToOrgId") + "）");
            }
        } catch (RuntimeException e) {
            done.add("回查订单失败：" + e.getMessage());
        }
        if (fresh.tech() != null) {
            done.add(fresh.simulatable() ? "要跑技师流程可以接着说「模拟这单」"
                    : "要跑技师流程也可以接着说「模拟这单」（" + fresh.tech().name() + " 没有 App 账号，签收到完成由客服账号代点）");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("done", done);
        return out;
    }
}
