package com.rescue.agent;

import com.rescue.controller.ExternalOrderController;
import com.rescue.util.PlatformTime;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 平台订单列表（{@code list_orders}）：按报案日期 + 来源查，可按状态筛选、按状态计数。
 * <p>
 * 平台按状态<b>区间</b>查：{@code beginCaseStatus} ~ {@code endCaseStatus}（{@code caseStatus} 它不认），{@code totalNum} 是准确总数。
 * 所以每个状态的单数只要各查一次、每次取一行；选的状态在状态码上连着就是一次查询，不连着的分段查了再按报案时间合并。
 */
class OrderList {

    /** 同时查几个 */
    private static final int PARALLEL = 4;
    private static final ExecutorService POOL = Executors.newFixedThreadPool(PARALLEL, r -> {
        Thread t = new Thread(r, "agent-order-list");
        t.setDaemon(true);
        return t;
    });

    /** 平台上见过的状态 */
    static final Map<Integer, String> STATUSES = new TreeMap<>(Map.of(0, "未派单", 10, "已派单", 20, "供应商已签收", 22, "供应商已调度",
            25, "救援中", 35, "救援失败", 36, "已完成", 38, "空驶", 40, "已取消"));

    /** 平台的叫法和口语；包含即可，先长后短 */
    private static final Map<String, Integer> NAMES = new LinkedHashMap<>();
    static {
        NAMES.put("未派单", 0);
        NAMES.put("已派单", 10);
        NAMES.put("签收", 20);
        NAMES.put("调度", 22);
        NAMES.put("救援中", 25);
        NAMES.put("救援失败", 35);
        NAMES.put("已完成", 36);
        NAMES.put("空驶", 38);
        NAMES.put("取消", 40);
    }

    private final ExternalOrderController orders;
    private final List<String> rowFields;

    OrderList(ExternalOrderController orders, List<String> rowFields) {
        this.orders = orders;
        this.rowFields = rowFields;
    }

    record Query(String beginDate, String endDate, Integer caseFromOrgId, Set<Integer> statuses, boolean countOnly, int page, int size) {
    }

    /** 状态码或状态名 → 状态码；不认识就拒，别悄悄当成「没有这种单」 */
    static Set<Integer> statuses(List<String> raw) {
        Set<Integer> out = new LinkedHashSet<>();
        for (String s : raw) {
            Integer code = s.matches("\\d+") ? (Integer) Integer.parseInt(s) : NAMES.entrySet().stream()
                    .filter(e -> s.contains(e.getKey())).map(Map.Entry::getValue).findFirst().orElse(null);
            if (code == null || !STATUSES.containsKey(code)) {
                throw new IllegalArgumentException("不认识的订单状态「" + s + "」，可选：" + String.join("、",
                        STATUSES.entrySet().stream().map(e -> e.getKey() + " " + e.getValue()).toList()));
            }
            out.add(code);
        }
        return out;
    }

    Map<String, Object> run(Query q) {
        String today = PlatformTime.now().toLocalDate().toString();
        String begin = q.beginDate() == null ? today : q.beginDate();
        String end = q.endDate() == null ? today : q.endDate();
        Map<String, Object> cond = new LinkedHashMap<>();
        cond.put("beginDate", begin);
        cond.put("endDate", end);
        if (q.caseFromOrgId() != null) cond.put("caseFromOrgId", q.caseFromOrgId());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("beginDate", begin);
        out.put("endDate", end);
        int from = (q.page() - 1) * q.size();

        if (q.statuses().isEmpty() && !q.countOnly()) {
            Page p = fetch(cond, null, from, q.size());
            out.put("total", p.total());
            page(out, q, p.rows(), p.total() == null ? p.rows().size() >= q.size() : from + p.rows().size() < p.total());
            return out;
        }

        // 第一单独查：没登录就先登录好，条件不对（日期范围太大）也在这里就报错
        int total = count(cond, null);
        List<Integer> codes = List.copyOf(STATUSES.keySet());
        List<Integer> counts = all(codes.stream().map(c -> CompletableFuture.supplyAsync(() -> count(cond, new Range(c, c)), POOL)).toList());
        out.put("total", total);
        List<Map<String, Object>> byStatus = new ArrayList<>();
        int matched = 0, known = 0;
        for (int i = 0; i < codes.size(); i++) {
            int n = counts.get(i);
            known += n;
            if (q.statuses().contains(codes.get(i))) matched += n;
            if (n > 0) byStatus.add(row(codes.get(i), STATUSES.get(codes.get(i)), n));
        }
        if (known < total) byStatus.add(row(null, "其他状态", total - known));
        out.put("byStatus", byStatus);
        if (q.countOnly()) return out;

        out.put("matched", matched);
        List<Range> ranges = ranges(q.statuses());
        List<Object> hit;
        if (ranges.size() == 1) {
            hit = fetch(cond, ranges.get(0), from, q.size()).rows();
        } else {
            List<Object> merged = new ArrayList<>();
            for (Page p : all(ranges.stream().map(r -> CompletableFuture.supplyAsync(() -> fetch(cond, r, 0, from + q.size()), POOL)).toList())) {
                merged.addAll(p.rows());
            }
            merged.sort(Comparator.comparing((Object r) -> OrderSimulation.str(((Map<?, ?>) r).get("caseReptTime"))).reversed());
            hit = merged.subList(Math.min(from, merged.size()), Math.min(from + q.size(), merged.size()));
        }
        page(out, q, hit, from + hit.size() < matched);
        return out;
    }

    record Range(int begin, int end) {
    }

    /** 状态码上挨着的并成一段（中间没有别的已知状态就算挨着），一段查一次 */
    static List<Range> ranges(Set<Integer> statuses) {
        List<Range> out = new ArrayList<>();
        boolean open = false;
        for (int code : STATUSES.keySet()) {
            boolean want = statuses.contains(code);
            if (want && open) out.set(out.size() - 1, new Range(out.get(out.size() - 1).begin(), code));
            else if (want) out.add(new Range(code, code));
            open = want;
        }
        return out;
    }

    private static Map<String, Object> row(Integer code, String name, int count) {
        Map<String, Object> row = new LinkedHashMap<>();
        if (code != null) row.put("caseStatus", code);
        row.put("name", name);
        row.put("count", count);
        return row;
    }

    private static <T> List<T> all(List<CompletableFuture<T>> jobs) {
        try {
            return jobs.stream().map(CompletableFuture::join).toList();
        } catch (CompletionException e) {
            throw e.getCause() instanceof RuntimeException r ? r : e;
        }
    }

    private void page(Map<String, Object> out, Query q, List<Object> rows, boolean more) {
        out.put("page", q.page());
        out.put("pageSize", q.size());
        out.put("count", rows.size());
        out.put("hasMore", more);
        List<Object> slim = new ArrayList<>();
        for (Object r : rows) slim.add(RescueAgentTools.pick(r, rowFields));
        out.put("rows", slim);
    }

    private record Page(List<Object> rows, Integer total) {
    }

    private int count(Map<String, Object> cond, Range range) {
        Page p = fetch(cond, range, 0, 1);
        if (p.total() == null) throw new IllegalStateException("平台没有返回订单总数");
        return p.total();
    }

    private Page fetch(Map<String, Object> cond, Range range, int start, int size) {
        Map<String, Object> body = new LinkedHashMap<>(cond);
        if (range != null) {
            body.put("beginCaseStatus", range.begin());
            body.put("endCaseStatus", range.end());
        }
        body.put("startRow", start);
        body.put("maxSize", size);
        Object data = RescueAgentTools.unwrap(orders.queryOrderManage(body));
        return new Page(RescueAgentTools.rowsOf(data), data instanceof Map<?, ?> m ? OrderSimulation.intOrNull(m.get("totalNum")) : null);
    }
}
