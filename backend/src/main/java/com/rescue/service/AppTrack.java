package com.rescue.service;

import com.rescue.util.CoordUtil;
import com.rescue.util.PlatformTime;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** 技师 App 点完成后一次性上传的整段定位轨迹（见 {@link ExternalRescueApiService#uploadAppTrack}） */
record AppTrack(List<Map<String, Object>> signToArrive, List<Map<String, Object>> arriveToFinish, double kilomiles) {

    /**
     * 把上报记录转成 App 轨迹：seq ≤ arriveCount 归「签收→到达」，其余归「到达→完成」；同一 seq 只留最后一次（重启续跑会重报）。
     * 记录里的坐标是高德 GCJ-02，转成 WGS-84（与真机一致）；时间是服务器本地时区（容器 UTC），转成北京时间。
     */
    static AppTrack of(List<TaskService.ReportLog> logs, int arriveCount, ZoneId logZone) {
        TreeMap<Integer, TaskService.ReportLog> bySeq = new TreeMap<>();
        if (logs != null) for (TaskService.ReportLog l : logs) bySeq.put(l.getSeq(), l);
        List<Map<String, Object>> a = new ArrayList<>(), b = new ArrayList<>();
        double km = 0;
        double[] prev = null;
        for (TaskService.ReportLog l : bySeq.values()) {
            double[] w;
            try {
                w = CoordUtil.gcj02ToWgs84(Double.parseDouble(l.getLon()), Double.parseDouble(l.getLat()));
            } catch (RuntimeException ex) {
                continue;
            }
            if (prev != null) km += haversineKm(prev, w);
            prev = w;
            String time = l.getTimestamp();
            try {
                time = LocalDateTime.parse(l.getTimestamp(), TaskService.FMT).atZone(logZone)
                        .withZoneSameInstant(PlatformTime.ZONE).toLocalDateTime().format(TaskService.FMT);
            } catch (RuntimeException ignored) {
                // 解析不了就原样
            }
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("lat", w[1]);
            p.put("lon", w[0]);
            p.put("type", "unknow");
            p.put("time", time);
            p.put("ang", -1.0);
            p.put("speed", -1.0);
            (l.getSeq() <= arriveCount ? a : b).add(p);
        }
        return new AppTrack(a, b, Math.round(km * 100) / 100.0);
    }

    private static double haversineKm(double[] p, double[] q) {
        double r = 6371.0088;
        double dLat = Math.toRadians(q[1] - p[1]), dLon = Math.toRadians(q[0] - p[0]);
        double h = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(p[1])) * Math.cos(Math.toRadians(q[1])) * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 2 * r * Math.asin(Math.sqrt(h));
    }
}
