package com.rescue.agent;

import com.rescue.dto.ApiResponse;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 各族工具共用：拼参数说明（JSON Schema）、读参数、精简结果。返回值都先 {@link #compact} 去掉空字段，省模型的上下文 */
public final class ToolSupport {

    private ToolSupport() {
    }

    static Map<String, Object> schema(Map<String, Object> props, String... required) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("type", "object");
        s.put("properties", props);
        if (required.length > 0) s.put("required", List.of(required));
        return s;
    }

    static Map<String, Object> str(String desc) {
        return Map.of("type", "string", "description", desc);
    }

    static Map<String, Object> integer(String desc) {
        return Map.of("type", "integer", "description", desc);
    }

    static Map<String, Object> number(String desc) {
        return Map.of("type", "number", "description", desc);
    }

    static Map<String, Object> bool(String desc) {
        return Map.of("type", "boolean", "description", desc);
    }

    static Map<String, Object> enumOf(String desc, String... values) {
        return Map.of("type", "string", "description", desc, "enum", List.of(values));
    }

    static double numArg(Map<String, Object> args, String key, double dft) {
        Object v = args.get(key);
        if (v instanceof Number n) return n.doubleValue();
        if (v != null) {
            try {
                return Double.parseDouble(String.valueOf(v).trim());
            } catch (NumberFormatException ignored) {
                // 按默认值走
            }
        }
        return dft;
    }

    static boolean boolArg(Map<String, Object> args, String key, boolean dft) {
        Object v = args.get(key);
        if (v instanceof Boolean b) return b;
        if (v != null) {
            String s = String.valueOf(v).trim();
            if ("true".equalsIgnoreCase(s)) return true;
            if ("false".equalsIgnoreCase(s)) return false;
        }
        return dft;
    }

    static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }

    /** 模拟只跑前 N km：不填 / ≤ 0 = 全程（0），否则夹在 0.5~100 */
    static double maxRouteKm(Map<String, Object> args) {
        double v = numArg(args, "maxRouteKm", 0);
        return v <= 0 ? 0 : clamp(v, 0.5, 100);
    }

    /** controller 的 ApiResponse 拆壳：非 200 抛异常，消息就是平台/后端给的中文原因 */
    static <T> T unwrap(ApiResponse<T> resp) {
        if (resp == null) throw new IllegalStateException("无响应");
        if (resp.getCode() != 200) throw new IllegalStateException(resp.getMsg());
        return resp.getData();
    }

    static String requireStr(Map<String, Object> args, String key) {
        String v = strArg(args, key, null);
        if (v == null) throw new IllegalArgumentException("缺少参数 " + key);
        return v;
    }

    static String strArg(Map<String, Object> args, String key, String dft) {
        Object v = args.get(key);
        if (v == null) return dft;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? dft : s;
    }

    static int intArg(Map<String, Object> args, String key, int dft) {
        Object v = args.get(key);
        if (v instanceof Number n) return n.intValue();
        if (v != null) {
            try {
                return Integer.parseInt(String.valueOf(v).trim());
            } catch (NumberFormatException ignored) {
                // 模型偶尔给 "第一页" 这种，按默认值走
            }
        }
        return dft;
    }

    /** 平台订单列表有时是数组，有时包在 list/records/rows 里（与 OrderQueryView 的兼容逻辑一致） */
    public static List<Object> rowsOf(Object data) {
        if (data instanceof List<?> l) return new ArrayList<>(l);
        if (data instanceof Map<?, ?> m) {
            for (String k : List.of("list", "records", "rows", "data")) {
                if (m.get(k) instanceof List<?> l) return new ArrayList<>(l);
            }
        }
        return new ArrayList<>();
    }

    static Object pick(Object row, List<String> fields) {
        if (!(row instanceof Map<?, ?> m)) return row;
        Map<String, Object> out = new LinkedHashMap<>();
        for (String f : fields) {
            Object v = m.get(f);
            if (!isEmpty(v)) out.put(f, v);
        }
        return out;
    }

    /** 递归去掉 null / 空串 / 空集合 */
    static Object compact(Object v) {
        if (v instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) {
                Object c = compact(e.getValue());
                if (!isEmpty(c)) out.put(String.valueOf(e.getKey()), c);
            }
            return out;
        }
        if (v instanceof Collection<?> c) {
            List<Object> out = new ArrayList<>();
            for (Object o : c) {
                Object x = compact(o);
                if (!isEmpty(x)) out.add(x);
            }
            return out;
        }
        return v;
    }

    private static boolean isEmpty(Object v) {
        return v == null
                || (v instanceof String s && s.isEmpty())
                || (v instanceof Map<?, ?> m && m.isEmpty())
                || (v instanceof Collection<?> c && c.isEmpty());
    }

    /** 模型有时把数组传成 "a,b" 字符串，两种都收 */
    static List<String> stringList(Object v) {
        List<String> out = new ArrayList<>();
        if (v instanceof Collection<?> c) {
            for (Object o : c) if (o != null && !String.valueOf(o).isBlank()) out.add(String.valueOf(o).trim());
        } else if (v != null) {
            for (String part : String.valueOf(v).split("[,，\\s]+")) if (!part.isBlank()) out.add(part.trim());
        }
        return out;
    }
}
