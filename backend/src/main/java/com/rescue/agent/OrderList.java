package com.rescue.agent;

import com.rescue.controller.ExternalOrderController;
import com.rescue.util.PlatformTime;

import java.util.ArrayList;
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
 * 平台的 {@code queryOrderManage} <b>不认状态条件</b>（2026-12-22 实测：带 {@code caseStatus} / {@code caseStatusList} 返回的和不带一样），
 * 认 {@code caseFromOrgId}，{@code totalNum} 是准确总数，一页能取 500 条。所以要按状态筛 / 计数时在这里把整个日期范围翻完再过滤，
 * 不让模型自己一页页数。
 */
class OrderList {

    static final int SCAN_PAGE = 500;
    /** 一次最多翻这么多单，超了就在结果里写明没翻完 */
    static final int MAX_SCAN = 5000;
    /** 同时取几页 */
    private static final int PARALLEL = 4;
    private static final ExecutorService POOL = Executors.newFixedThreadPool(PARALLEL, r -> {
        Thread t = new Thread(r, "agent-order-list");
        t.setDaemon(true);
        return t;
    });

    /** 平台的叫法和口语；包含即可，先长后短 */
    private static final Map<String, Integer> NAMES = new LinkedHashMap<>();
    static {
        NAMES.put("未派单", 0);
        NAMES.put("已派单", 10);
        NAMES.put("签收", 20);
        NAMES.put("调度", 22);
        NAMES.put("救援中", 25);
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
            if (code == null) throw new IllegalArgumentException("不认识的订单状态「" + s + "」，可选：0 未派单、10 已派单、20 供应商已签收、22 供应商已调度、25 救援中、36 已完成、38 空驶、40 已取消");
            out.add(code);
        }
        return out;
    }

    Map<String, Object> run(Query q) {
        String today = PlatformTime.now().toLocalDate().toString();
        String begin = q.beginDate() == null ? today : q.beginDate();
        String end = q.endDate() == null ? today : q.endDate();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("beginDate", begin);
        out.put("endDate", end);
        int from = (q.page() - 1) * q.size();

        if (q.statuses().isEmpty() && !q.countOnly()) {
            Page p = fetch(begin, end, q.caseFromOrgId(), from, q.size());
            out.put("total", p.total());
            page(out, q, p.rows(), p.total() == null ? p.rows().size() >= q.size() : from + p.rows().size() < p.total());
            return out;
        }

        // 翻页期间有新单进来会把后面的往后挤，同一单可能出现两次，按单号去重
        Map<String, Map<?, ?>> all = new LinkedHashMap<>();
        Page first = fetch(begin, end, q.caseFromOrgId(), 0, SCAN_PAGE);
        List<Page> pages = new ArrayList<>(List.of(first));
        boolean complete;
        if (first.total() != null) {
            // 平台一页要 3~5 秒，知道总数就几页一起取
            int last = Math.min(first.total(), MAX_SCAN);
            for (int start = SCAN_PAGE; start < last; start += SCAN_PAGE * PARALLEL) {
                List<CompletableFuture<Page>> jobs = new ArrayList<>();
                for (int k = 0; k < PARALLEL && start + k * SCAN_PAGE < last; k++) {
                    int at = start + k * SCAN_PAGE;
                    jobs.add(CompletableFuture.supplyAsync(() -> fetch(begin, end, q.caseFromOrgId(), at, SCAN_PAGE), POOL));
                }
                try {
                    for (CompletableFuture<Page> f : jobs) pages.add(f.join());
                } catch (CompletionException e) {
                    throw e.getCause() instanceof RuntimeException r ? r : e;
                }
            }
            complete = first.total() <= MAX_SCAN;
        } else {
            while (pages.get(pages.size() - 1).rows().size() >= SCAN_PAGE && pages.size() * SCAN_PAGE < MAX_SCAN) {
                pages.add(fetch(begin, end, q.caseFromOrgId(), pages.size() * SCAN_PAGE, SCAN_PAGE));
            }
            complete = pages.get(pages.size() - 1).rows().size() < SCAN_PAGE;
        }
        for (Page p : pages) for (Object o : p.rows()) if (o instanceof Map<?, ?> m) all.putIfAbsent(String.valueOf(m.get("caseId")), m);
        Map<Integer, Integer> counts = new TreeMap<>();
        Map<Integer, String> names = new LinkedHashMap<>();
        List<Object> hit = new ArrayList<>();
        for (Map<?, ?> m : all.values()) {
            Integer st = OrderSimulation.intOrNull(m.get("caseStatus"));
            int code = st == null ? -1 : st;
            counts.merge(code, 1, Integer::sum);
            names.putIfAbsent(code, OrderSimulation.str(m.get("caseStatusName")));
            if (q.statuses().contains(code)) hit.add(m);
        }
        out.put("total", all.size());
        List<Map<String, Object>> byStatus = new ArrayList<>();
        counts.forEach((code, n) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("caseStatus", code);
            row.put("name", names.get(code));
            row.put("count", n);
            byStatus.add(row);
        });
        out.put("byStatus", byStatus);
        if (!complete) out.put("warning", "这个范围单太多，只统计了最新的 " + all.size() + " 单，数字不是全部；缩小日期或指定来源再查");
        if (q.countOnly()) return out;
        out.put("matched", hit.size());
        int a = Math.min(from, hit.size()), b = Math.min(from + q.size(), hit.size());
        page(out, q, hit.subList(a, b), b < hit.size());
        return out;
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

    private Page fetch(String begin, String end, Integer fromOrg, int start, int size) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("beginDate", begin);
        body.put("endDate", end);
        body.put("startRow", start);
        body.put("maxSize", size);
        if (fromOrg != null) body.put("caseFromOrgId", fromOrg);
        Object data = RescueAgentTools.unwrap(orders.queryOrderManage(body));
        return new Page(RescueAgentTools.rowsOf(data), data instanceof Map<?, ?> m ? OrderSimulation.intOrNull(m.get("totalNum")) : null);
    }
}
