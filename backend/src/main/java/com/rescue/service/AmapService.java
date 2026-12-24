package com.rescue.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

/**
 * 高德 Web 服务（驾车路径 / 逆地理）+ 路线重采样 / 随机终点，是 {@code frontend/src/utils/amap.ts} 同名函数的后端版，
 * 算法保持一致（ROAD_FACTOR 1.3、±15% 校正、最多 4 次、换方位角），给自然语言控制在服务端跑模拟用。
 * key 走 {@code AMAP_SERVICE_KEY}，与前端的 {@code VITE_AMAP_SERVICE_KEY} 是同一个「Web 服务」类型的 key。
 * 不走 HTTP_PROXY_*（那是给 SOS 平台配的）。
 */
@Slf4j
@Service
public class AmapService {

    static final double ROAD_FACTOR = 1.3;
    static final double MILEAGE_TOLERANCE = 0.15;
    /** 随机终点最多换几个方向（每个方向最多 4 次规划） */
    static final int DEST_ROUNDS = 3;
    /**
     * 高德按账号限并发：不管几个线程在用，两次请求至少隔开这么久（批量模拟几位技师同时开跑，会一起来规划路线）；
     * 仍撞上限（页面和这里用同一个 key）就等一下再试，见 {@link #get}
     */
    private static final long GAP_MS = 200;
    private static final long BUSY_WAIT_MS = 600;
    private static final int TRIES = 4;

    private final String key;
    private final RestTemplate http;
    private final Random random;
    private final long gapMs;
    private final long busyWaitMs;
    /** 下一次请求最早什么时候能发 */
    private long nextAt;

    @Autowired
    public AmapService(@Value("${amap.service-key:}") String key) {
        this(key, defaultHttp(), new Random(), GAP_MS, BUSY_WAIT_MS);
    }

    AmapService(String key, RestTemplate http, Random random) {
        this(key, http, random, 0, 0);
    }

    private AmapService(String key, RestTemplate http, Random random, long gapMs, long busyWaitMs) {
        this.key = key == null ? "" : key.trim();
        this.http = http;
        this.random = random;
        this.gapMs = gapMs;
        this.busyWaitMs = busyWaitMs;
    }

    private static RestTemplate defaultHttp() {
        SimpleClientHttpRequestFactory f = new SimpleClientHttpRequestFactory();
        f.setConnectTimeout(8_000);
        f.setReadTimeout(15_000);
        return new RestTemplate(f);
    }

    public record Point(String lon, String lat) {
        public double lonD() {
            return Double.parseDouble(lon);
        }

        public double latD() {
            return Double.parseDouble(lat);
        }
    }

    public record Route(List<Point> points, int distanceMeters, int durationSeconds) {
    }

    public record Destination(Point point, double km, String address, String adcode) {
    }

    /** 行政区：建单时撒点的中心；{@code province} 只有直辖市会和 name 相同 */
    public record City(String name, String adcode, Point center, String level) {
    }

    /** 逆地理的结构化结果：建单要 adcode（= rescueCountyCode），车牌前缀要省 + 地市名 */
    public record Geo(String address, String adcode, String province, String city) {
    }

    /** 地理编码结果：地址文本 → 坐标 + 格式化地址 + 区县编码 */
    public record Located(Point point, String address, String adcode, String province, String city) {
    }

    /** 直辖市在高德行政区里是 province 级，当地市用 */
    private static final java.util.Set<String> MUNICIPALITIES = java.util.Set.of("110000", "120000", "310000", "500000");

    public boolean configured() {
        return !key.isEmpty();
    }

    /** 所有接口都从这里走：排队发，撞上并发上限等一下再试；别的失败原样返回，由调用方判断 */
    @SuppressWarnings("unchecked")
    private Map<String, Object> get(URI uri) {
        for (int attempt = 1; ; attempt++) {
            waitTurn();
            Map<String, Object> data = http.getForObject(uri, Map.class);
            if (attempt == TRIES || data == null || !tooFrequent(data)) return data;
            log.info("[amap] 撞上并发上限（{}），第 {} 次重试", data.get("info"), attempt);
            sleep(busyWaitMs * attempt);
        }
    }

    private void waitTurn() {
        long wait;
        synchronized (this) {
            long now = System.currentTimeMillis();
            long at = Math.max(now, nextAt);
            nextAt = at + gapMs;
            wait = at - now;
        }
        sleep(wait);
    }

    /** CUQPS / CKQPS / CQPS_HAS_EXCEEDED_THE_LIMIT、ACCESS_TOO_FREQUENT：过一会儿就好，和当天用量超限（DAILY…）不是一回事 */
    private static boolean tooFrequent(Map<String, Object> data) {
        String info = String.valueOf(data.get("info"));
        return info.contains("QPS_HAS_EXCEEDED") || info.contains("ACCESS_TOO_FREQUENT");
    }

    private static String why(Map<String, Object> data) {
        if (data == null) return "高德没有响应";
        if (tooFrequent(data)) return "高德地图请求太多，过一会儿再试";
        String info = String.valueOf(data.get("info"));
        return info.contains("DAILY_QUERY_OVER_LIMIT") ? "高德地图今天的调用次数用完了" : info;
    }

    /** 驾车路径规划（policy=0），把各 step 的 polyline 拼成一条点序列 */
    @SuppressWarnings("unchecked")
    public Route planDriving(Point origin, Point destination) {
        requireKey();
        URI uri = UriComponentsBuilder.fromUriString("https://restapi.amap.com/v3/direction/driving")
                .queryParam("key", key)
                .queryParam("origin", origin.lon() + "," + origin.lat())
                .queryParam("destination", destination.lon() + "," + destination.lat())
                .queryParam("policy", 0)
                .queryParam("output", "JSON")
                .build().encode().toUri();
        Map<String, Object> data = get(uri);
        if (data == null || !"1".equals(String.valueOf(data.get("status")))) {
            throw new IllegalStateException("路径规划失败：" + why(data));
        }
        Map<String, Object> route = (Map<String, Object>) data.get("route");
        List<Map<String, Object>> paths = route == null ? null : (List<Map<String, Object>>) route.get("paths");
        if (paths == null || paths.isEmpty()) throw new IllegalStateException("路径规划无路线数据");
        Map<String, Object> path = paths.get(0);
        List<Point> points = new ArrayList<>();
        Object steps = path.get("steps");
        if (steps instanceof List<?> list) {
            for (Object s : list) {
                if (!(s instanceof Map<?, ?> step) || step.get("polyline") == null) continue;
                for (String pair : String.valueOf(step.get("polyline")).split(";")) {
                    String[] xy = pair.split(",");
                    if (xy.length == 2 && !xy[0].isBlank() && !xy[1].isBlank()) points.add(new Point(xy[0], xy[1]));
                }
            }
        }
        if (points.size() < 2) throw new IllegalStateException("路径规划返回的轨迹点不足");
        return new Route(points, parseInt(path.get("distance")), parseInt(path.get("duration")));
    }

    /** 逆地理：只取格式化地址 + adcode；查不到回 null */
    public String[] regeo(Point p) {
        Geo g = regeoDetail(p);
        return g == null ? null : new String[]{g.address(), g.adcode()};
    }

    /** 逆地理（带省 / 地市名）；查不到地址回 null。直辖市的 city 字段高德给空数组，此时用省名 */
    @SuppressWarnings("unchecked")
    public Geo regeoDetail(Point p) {
        requireKey();
        URI uri = UriComponentsBuilder.fromUriString("https://restapi.amap.com/v3/geocode/regeo")
                .queryParam("key", key)
                .queryParam("location", p.lon() + "," + p.lat())
                .queryParam("extensions", "base")
                .queryParam("radius", 1000)
                .queryParam("output", "JSON")
                .build().encode().toUri();
        Map<String, Object> data = get(uri);
        if (data == null || !"1".equals(String.valueOf(data.get("status")))) return null;
        Map<String, Object> regeo = (Map<String, Object>) data.get("regeocode");
        if (regeo == null) return null;
        Object addr = regeo.get("formatted_address");
        Map<String, Object> comp = (Map<String, Object>) regeo.get("addressComponent");
        // 高德查不到时字段是空数组 []，不是空串
        String address = addr instanceof String s ? s : "";
        String adcode = textOf(comp, "adcode");
        String province = textOf(comp, "province");
        String city = textOf(comp, "city");
        return address.isEmpty() ? null : new Geo(address, adcode, province, city.isEmpty() ? province : city);
    }

    private static String textOf(Map<String, Object> m, String k) {
        return m != null && m.get(k) instanceof String s ? s : "";
    }

    /**
     * 地理编码：把中文地址解析成经纬度 + 格式化地址 + adcode（{@code /v3/geocode/geo}）。
     * {@code cityHint} 可选（如订单原所在城市），带上避免同名道路落到别的城市；查不到时退回全国查一次。
     */
    @SuppressWarnings("unchecked")
    public Located geocode(String address, String cityHint) {
        requireKey();
        if (address == null || address.isBlank()) return null;
        Located hit = geocodeOnce(address.trim(), cityHint == null ? "" : cityHint.trim());
        if (hit == null && cityHint != null && !cityHint.isBlank()) {
            hit = geocodeOnce(address.trim(), "");
        }
        return hit;
    }

    @SuppressWarnings("unchecked")
    private Located geocodeOnce(String address, String city) {
        UriComponentsBuilder ub = UriComponentsBuilder.fromUriString("https://restapi.amap.com/v3/geocode/geo")
                .queryParam("key", key)
                .queryParam("address", address)
                .queryParam("output", "JSON");
        if (!city.isEmpty()) ub.queryParam("city", city);
        URI uri = ub.build().encode().toUri();
        Map<String, Object> data = get(uri);
        if (data == null || !"1".equals(String.valueOf(data.get("status")))) return null;
        Object raw = data.get("geocodes");
        if (!(raw instanceof List<?> list) || list.isEmpty() || !(list.get(0) instanceof Map<?, ?> first)) return null;
        Map<String, Object> g = (Map<String, Object>) first;
        String loc = textOf(g, "location");
        String[] xy = loc.split(",");
        if (xy.length != 2 || xy[0].isBlank() || xy[1].isBlank()) return null;
        String formatted = textOf(g, "formatted_address");
        String adcode = textOf(g, "adcode");
        String province = textOf(g, "province");
        String resolvedCity = textOf(g, "city");
        return new Located(new Point(xy[0], xy[1]), formatted.isEmpty() ? address : formatted,
                adcode, province, resolvedCity.isEmpty() ? province : resolvedCity);
    }

    /**
     * 按名字找地市（「南京」「南京市」「江宁区」都行，取高德第一个匹配）。省级只认直辖市——
     * 在整个省的中心撒点没有意义，要用户说到地市。找不到回 null。
     */
    @SuppressWarnings("unchecked")
    public City district(String keywords) {
        requireKey();
        URI uri = UriComponentsBuilder.fromUriString("https://restapi.amap.com/v3/config/district")
                .queryParam("key", key)
                .queryParam("keywords", keywords)
                .queryParam("subdistrict", 0)
                .queryParam("extensions", "base")
                .build().encode().toUri();
        Map<String, Object> data = get(uri);
        if (data == null || !"1".equals(String.valueOf(data.get("status")))) {
            throw new IllegalStateException("行政区查询失败：" + why(data));
        }
        Object list = data.get("districts");
        if (!(list instanceof List<?> ds) || ds.isEmpty() || !(ds.get(0) instanceof Map<?, ?> d0)) return null;
        Map<String, Object> d = (Map<String, Object>) d0;
        String level = textOf(d, "level");
        String adcode = textOf(d, "adcode");
        String[] center = textOf(d, "center").split(",");
        if (center.length != 2) return null;
        if ("province".equals(level) && !MUNICIPALITIES.contains(adcode)) {
            throw new IllegalArgumentException("「" + keywords + "」是省份，请说到地市（如 南京 / 苏州）");
        }
        if ("country".equals(level)) return null;
        return new City(textOf(d, "name"), adcode, new Point(center[0], center[1]), level);
    }

    /** 以 center 为圆心、radiusMeters 为半径的圆内均匀取一点（与前端 randomPointInCircle 一致） */
    public Point randomPoint(Point center, double radiusMeters) {
        double distance = radiusMeters * Math.sqrt(random.nextDouble());
        return offset(center, distance, random.nextDouble() * 360);
    }

    /**
     * 从起点按目标驾车里程反推一个终点：直线 target/1.3 起步，规划后按比值缩放，直到驾车里程在 ±15% 内（每个方向最多 4 次）；
     * 某方向规划不出路线就转 90~180°。一个方向缩放到头仍差得远（起点在景区 / 湖边 / 路网稀疏，实测钟山风景区 5 km 只找到 1 km），
     * 换个方向重来，最多 {@link #DEST_ROUNDS} 个方向，取全程最接近目标的。终点只用来生成 GPS 轨迹，不回传平台。
     */
    public Destination pickDestination(Point origin, double targetKm) {
        Point bestPoint = null;
        double bestKm = 0;
        double bearing = random.nextDouble() * 360;
        for (int round = 0; round < DEST_ROUNDS; round++) {
            double straight = targetKm * 1000 / ROAD_FACTOR;
            for (int attempt = 0; attempt < 4; attempt++) {
                Point candidate = offset(origin, straight, bearing);
                double km;
                try {
                    km = planDriving(origin, candidate).distanceMeters() / 1000.0;
                } catch (RuntimeException e) {
                    bearing = (bearing + 90 + random.nextDouble() * 90) % 360;
                    continue;
                }
                // 0 = 起终点贴到了同一个路口（景区、江边），跑不了模拟，不算候选
                if (km > 0 && (bestPoint == null || Math.abs(km - targetKm) < Math.abs(bestKm - targetKm))) {
                    bestPoint = candidate;
                    bestKm = km;
                }
                if (km > 0 && Math.abs(km - targetKm) / targetKm <= MILEAGE_TOLERANCE) break;
                double ratio = km > 0 ? Math.min(Math.max(targetKm / km, 0.3), 3) : 2;
                // 直线放到目标的 3 倍还不够，这个方向没救了
                straight = Math.min(targetKm * 3000, Math.max(300, straight * ratio));
            }
            if (bestPoint != null && Math.abs(bestKm - targetKm) / targetKm <= MILEAGE_TOLERANCE) break;
            bearing = (bearing + 100 + random.nextDouble() * 160) % 360;
        }
        if (bestPoint == null) throw new IllegalStateException("随机终点生成失败：该起点几个方向都规划不出驾车路线");
        String[] geo = null;
        try {
            geo = regeo(bestPoint);
        } catch (RuntimeException e) {
            log.warn("[amap] 随机终点逆地理失败（不影响模拟）: {}", e.getMessage());
        }
        return new Destination(bestPoint, Math.round(bestKm * 10) / 10.0,
                geo == null ? "随机终点" : geo[0], geo == null ? "" : geo[1]);
    }

    /** 沿折线只留前 {@code meters} 米（最后一段按比例插值出截断点）；不够长或 meters ≤ 0 原样返回 */
    public static List<Point> truncate(List<Point> raw, double meters) {
        if (raw.size() < 2 || meters <= 0) return raw;
        List<Point> out = new ArrayList<>();
        out.add(raw.get(0));
        double walked = 0;
        for (int i = 1; i < raw.size(); i++) {
            Point prev = raw.get(i - 1);
            Point curr = raw.get(i);
            double seg = haversine(prev, curr);
            if (walked + seg >= meters) {
                double t = seg <= 0 ? 0 : (meters - walked) / seg;
                out.add(new Point(
                        String.format(Locale.ROOT, "%.7f", prev.lonD() + t * (curr.lonD() - prev.lonD())),
                        String.format(Locale.ROOT, "%.7f", prev.latD() + t * (curr.latD() - prev.latD()))));
                return out;
            }
            walked += seg;
            out.add(curr);
        }
        return raw;
    }

    /** 按固定步长（米）沿折线等距重采样，与前端 resampleRoute 一致：首点保留，不补终点 */
    public static List<Point> resample(List<Point> raw, double stepMeters) {
        if (raw.size() < 2 || stepMeters <= 0) return raw;
        List<Point> out = new ArrayList<>();
        out.add(raw.get(0));
        double accumulated = 0;
        for (int i = 1; i < raw.size(); i++) {
            Point prev = raw.get(i - 1);
            Point curr = raw.get(i);
            double seg = haversine(prev, curr);
            if (seg <= 0) continue;
            double remaining = seg;
            double t = 0;
            while (accumulated + remaining >= stepMeters) {
                double need = stepMeters - accumulated;
                t += need / seg;
                out.add(new Point(
                        String.format(Locale.ROOT, "%.7f", prev.lonD() + t * (curr.lonD() - prev.lonD())),
                        String.format(Locale.ROOT, "%.7f", prev.latD() + t * (curr.latD() - prev.latD()))));
                remaining -= need;
                accumulated = 0;
            }
            accumulated += remaining;
        }
        return out;
    }

    public static double haversine(Point a, Point b) {
        double r = 6371000;
        double dLat = Math.toRadians(b.latD() - a.latD());
        double dLon = Math.toRadians(b.lonD() - a.lonD());
        double h = Math.pow(Math.sin(dLat / 2), 2)
                + Math.cos(Math.toRadians(a.latD())) * Math.cos(Math.toRadians(b.latD())) * Math.pow(Math.sin(dLon / 2), 2);
        return r * 2 * Math.atan2(Math.sqrt(h), Math.sqrt(1 - h));
    }

    /** 从起点按方位角（0=正北，顺时针）推 meters 米 */
    public static Point offset(Point from, double meters, double bearingDeg) {
        double rad = Math.toRadians(bearingDeg);
        double dLat = meters * Math.cos(rad) / 111320;
        double dLon = meters * Math.sin(rad) / (111320 * Math.cos(Math.toRadians(from.latD())));
        return new Point(String.format(Locale.ROOT, "%.6f", from.lonD() + dLon), String.format(Locale.ROOT, "%.6f", from.latD() + dLat));
    }

    private void requireKey() {
        if (key.isEmpty()) throw new IllegalStateException("未配置高德 Web 服务 key：请在 .env 设置 AMAP_SERVICE_KEY");
    }

    private static int parseInt(Object v) {
        try {
            return (int) Double.parseDouble(String.valueOf(v));
        } catch (NumberFormatException e) {
            return 0;
        }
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
