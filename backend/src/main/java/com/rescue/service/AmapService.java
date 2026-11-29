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
    /** 高德 Web 服务有 QPS 限制，连续调用之间留个间隔 */
    private static final long GAP_MS = 120;

    private final String key;
    private final RestTemplate http;
    private final Random random;

    @Autowired
    public AmapService(@Value("${amap.service-key:}") String key) {
        this(key, defaultHttp(), new Random());
    }

    AmapService(String key, RestTemplate http, Random random) {
        this.key = key == null ? "" : key.trim();
        this.http = http;
        this.random = random;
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

    public boolean configured() {
        return !key.isEmpty();
    }

    /** 驾车路径规划（policy=0），把各 step 的 polyline 拼成一条点序列 */
    @SuppressWarnings("unchecked")
    public Route planDriving(Point origin, Point destination) {
        requireKey();
        URI uri = UriComponentsBuilder.fromHttpUrl("https://restapi.amap.com/v3/direction/driving")
                .queryParam("key", key)
                .queryParam("origin", origin.lon() + "," + origin.lat())
                .queryParam("destination", destination.lon() + "," + destination.lat())
                .queryParam("policy", 0)
                .queryParam("output", "JSON")
                .build().encode().toUri();
        Map<String, Object> data = http.getForObject(uri, Map.class);
        if (data == null || !"1".equals(String.valueOf(data.get("status")))) {
            throw new IllegalStateException("路径规划失败：" + (data == null ? "无响应" : data.get("info")));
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
    @SuppressWarnings("unchecked")
    public String[] regeo(Point p) {
        requireKey();
        URI uri = UriComponentsBuilder.fromHttpUrl("https://restapi.amap.com/v3/geocode/regeo")
                .queryParam("key", key)
                .queryParam("location", p.lon() + "," + p.lat())
                .queryParam("extensions", "base")
                .queryParam("radius", 1000)
                .queryParam("output", "JSON")
                .build().encode().toUri();
        Map<String, Object> data = http.getForObject(uri, Map.class);
        if (data == null || !"1".equals(String.valueOf(data.get("status")))) return null;
        Map<String, Object> regeo = (Map<String, Object>) data.get("regeocode");
        if (regeo == null) return null;
        Object addr = regeo.get("formatted_address");
        Map<String, Object> comp = (Map<String, Object>) regeo.get("addressComponent");
        // 高德查不到时字段是空数组 []，不是空串
        String address = addr instanceof String s ? s : "";
        String adcode = comp != null && comp.get("adcode") instanceof String s ? s : "";
        return address.isEmpty() ? null : new String[]{address, adcode};
    }

    /**
     * 从起点按目标驾车里程反推一个终点：直线 target/1.3 起步，规划后按比值缩放，直到驾车里程在 ±15% 内（最多 4 次，取最接近的）；
     * 某方向规划不出路线就转 90~180°。终点只用来生成 GPS 轨迹，不回传平台。
     */
    public Destination pickDestination(Point origin, double targetKm) {
        double straight = targetKm * 1000 / ROAD_FACTOR;
        double bearing = random.nextDouble() * 360;
        Point bestPoint = null;
        double bestKm = 0;
        for (int attempt = 0; attempt < 4; attempt++) {
            Point candidate = offset(origin, straight, bearing);
            double km;
            try {
                km = planDriving(origin, candidate).distanceMeters() / 1000.0;
            } catch (RuntimeException e) {
                bearing = (bearing + 90 + random.nextDouble() * 90) % 360;
                pause();
                continue;
            }
            pause();
            if (bestPoint == null || Math.abs(km - targetKm) < Math.abs(bestKm - targetKm)) {
                bestPoint = candidate;
                bestKm = km;
            }
            if (km > 0 && Math.abs(km - targetKm) / targetKm <= MILEAGE_TOLERANCE) break;
            double ratio = km > 0 ? Math.min(Math.max(targetKm / km, 0.3), 3) : 2;
            straight = Math.max(300, straight * ratio);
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

    private static void pause() {
        try {
            Thread.sleep(GAP_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
