package com.rescue.agent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

/**
 * 建单后接着做的那一步（{@code create_orders} 的 {@code then}）：派单，或启动模拟。一张确认卡管到底。
 * <p>
 * 建单前还没有单号，后一步只能等建完再预检——直接调现成的 {@code dispatch_order} / {@code simulate_order(s)} 工具，
 * 规则和分两步说完全一样。订单已经建在平台上、删不掉，所以后一步失败<b>不抛异常</b>：照样回建好的单号，原因写进 {@code done}。
 */
record CreateThen(String action, String company, List<String> technicians, double maxRouteKm, String stopAfter) {

    static final String DISPATCH = "dispatch";
    static final String SIMULATE = "simulate";

    CreateThen {
        technicians = technicians == null ? List.of() : List.copyOf(technicians);
    }

    /** 没要求后一步回 null；参数对不上直接拒绝，别等订单建好了才发现 */
    static CreateThen of(String action, String company, List<String> technicians, double maxRouteKm, String stopAfter, int count) {
        CreateThen t = new CreateThen(action, company, technicians, maxRouteKm, stopAfter);
        if (action == null) {
            if (company != null || !t.technicians.isEmpty() || maxRouteKm > 0 || stopAfter != null) {
                throw new IllegalArgumentException("company / technicians / maxRouteKm / stopAfter 是建完后接着派单或模拟用的，要同时填 then（dispatch 或 simulate）");
            }
            return null;
        }
        switch (action) {
            case DISPATCH -> {
                if (maxRouteKm > 0 || stopAfter != null) {
                    throw new IllegalArgumentException("maxRouteKm / stopAfter 只有 then=simulate 才有用");
                }
                if (t.technicians.size() > 1) throw new IllegalArgumentException("then=dispatch 只能调度给一位技师；要分给几位技师就建完再逐单 dispatch_order");
            }
            case SIMULATE -> {
                if (company != null && !company.matches("\\d+")) {
                    throw new IllegalArgumentException("then=simulate 的 company 要填救援公司编号");
                }
                if (count == 1 && t.technicians.size() > 1) throw new IllegalArgumentException("只建 1 单，技师只能点一位");
                boolean midway = stopAfter != null && !"dispatched".equals(stopAfter);
                if (midway && !t.technicians.isEmpty() && t.technicians.size() < count) {
                    throw new IllegalArgumentException("停在中途时每位技师只能分一单，" + count + " 单要点 " + count + " 位技师，或者不点名");
                }
            }
            default -> throw new IllegalArgumentException("then 只能是 dispatch 派单 / simulate 模拟，收到「" + action + "」");
        }
        return t;
    }

    boolean simulate() {
        return SIMULATE.equals(action);
    }

    String title() {
        return simulate() ? "并启动模拟" : "并派单";
    }

    /** 确认卡最后一段：建完之后会接着动平台的哪些东西 */
    String summary(int count, boolean autoOnDuty) {
        String who = technicians.isEmpty() ? null : String.join("、", technicians);
        StringBuilder sb = new StringBuilder("\n\n建好后接着做（不再另外确认，只处理建成功的单）：");
        String to = company == null ? "本系统默认救援公司" : "救援公司 " + company;
        if (!simulate()) {
            sb.append("\n· 派单给 ").append(to);
            sb.append(who == null ? "，不调度技师" : "，并调度技师 " + who);
            if (who != null && count > 1) sb.append("（⚠ 同一位技师名下多单，之后只能一单一单跑）");
            sb.append("，不启动模拟");
        } else {
            sb.append("\n· 派单给 ").append(to).append(who == null ? "、技师自动分配空闲的" : "、技师用 " + who)
                    .append("，然后").append("dispatched".equals(stopAfter) ? "停在「已调度」，不启动模拟" : "启动 GPS 模拟并自动走技师流程")
                    .append(count > 1 ? "；多单按技师排队，在后台跑" : "");
            if (maxRouteKm > 0) sb.append("\n· 每单只跑前 ").append(maxRouteKm).append(" km（平台目的地不变）");
            if (stopAfter != null && !"dispatched".equals(stopAfter)) {
                sb.append("\n· 只走到「").append(OrderSimulation.STOP_LABEL.get(stopAfter)).append("」就停");
            }
            if (autoOnDuty && !"dispatched".equals(stopAfter)) sb.append("\n⚠ ").append(OrderSimulation.AUTO_DUTY_NOTE);
            sb.append("\n⚠ 平台要是已经把新单自动派给别家，会先改派或收回再派");
        }
        sb.append("\n· 这一步要等有了单号才能预检，没做成的话订单仍留在平台上，结果里会写原因");
        return sb.toString();
    }

    /**
     * @param propose 工具名 + 参数 → 预检出的操作（现成的写工具，见 {@link CreateTools}）
     * @return 建单结果 + 后一步结果；有 taskId / batchId 就带到顶层，页面据此挂进度卡
     */
    Map<String, Object> run(OrderCreation.Result created, BiFunction<String, Map<String, Object>, PendingActions.Proposal> propose) {
        List<String> ids = created.caseIds();
        List<String> done = new ArrayList<>(created.done());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caseIds", ids);
        out.put("ok", created.ok());
        out.put("fail", created.fail());
        String label = simulate() ? "启动模拟" : "派单";
        boolean followed = false;
        if (ids.isEmpty()) {
            done.add("没有建成功的单，没有" + label);
        } else {
            try {
                Object res = propose.apply(tool(ids.size()), args(ids)).executor().get();
                followed = true;
                done.add("── 接着" + label + " ──");
                if (res instanceof OrderSimulation.Result r) {
                    done.addAll(r.done());
                    if (r.taskId() != null) out.put("taskId", r.taskId());
                } else if (res instanceof Map<?, ?> m) {
                    if (m.get("done") instanceof List<?> l) for (Object o : l) done.add(String.valueOf(o));
                    if (m.get("batchId") != null) out.put("batchId", m.get("batchId"));
                }
            } catch (RuntimeException e) {
                done.add("⚠ 订单已经建好，但" + label + "没成：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage())
                        + "。不要重新建单，处理后对这几单重新" + label + "就行");
            }
        }
        out.put("followed", followed);
        out.put("done", done);
        return out;
    }

    private String tool(int n) {
        return !simulate() ? "dispatch_order" : n == 1 ? "simulate_order" : "simulate_orders";
    }

    private Map<String, Object> args(List<String> ids) {
        Map<String, Object> a = new LinkedHashMap<>();
        if (!simulate()) {
            a.put("caseIds", ids);
            if (company != null) a.put("company", company);
            if (!technicians.isEmpty()) a.put("technician", technicians.get(0));
            return a;
        }
        if (ids.size() == 1) {
            a.put("caseId", ids.get(0));
            if (!technicians.isEmpty()) a.put("tech", technicians.get(0));
        } else {
            a.put("caseIds", ids);
            if (!technicians.isEmpty()) a.put("techs", technicians);
        }
        if (company != null) a.put("rescueOrgId", Integer.valueOf(company));
        if (maxRouteKm > 0) a.put("maxRouteKm", maxRouteKm);
        if (stopAfter != null) a.put("stopAfter", stopAfter);
        return a;
    }
}
