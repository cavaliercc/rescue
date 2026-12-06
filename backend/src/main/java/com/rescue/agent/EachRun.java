package com.rescue.agent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** 一张确认卡里的多项逐个执行（多条报备、批量派单共用）：单项失败记下原因接着做，全部失败才抛 */
final class EachRun {

    private EachRun() {
    }

    /**
     * @param unit   计数单位（「条」「单」）
     * @param label  每项在结果里的名字
     * @param action 执行一项，返回的 {@code done} 列表压成一句
     */
    static <T> Map<String, Object> run(List<T> items, String unit, Function<T, String> label,
                                       Function<T, Map<String, Object>> action) {
        List<String> lines = new ArrayList<>();
        int ok = 0;
        for (int i = 0; i < items.size(); i++) {
            T item = items.get(i);
            String head = (i + 1) + ". " + label.apply(item) + "：";
            try {
                Object done = action.apply(item).get("done");
                lines.add(head + (done instanceof List<?> l ? String.join("；", l.stream().map(String::valueOf).toList()) : done));
                ok++;
            } catch (RuntimeException e) {
                lines.add(head + "失败 " + e.getMessage());
            }
        }
        int n = items.size();
        if (ok == 0) throw new IllegalStateException(n + " " + unit + "全部失败：\n" + String.join("\n", lines));
        List<String> done = new ArrayList<>();
        done.add("已完成 " + ok + " / " + n + " " + unit + (ok < n ? "，" + (n - ok) + " " + unit + "失败（原因见下）" : ""));
        done.addAll(lines);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", ok);
        out.put("failed", n - ok);
        out.put("done", done);
        return out;
    }
}
