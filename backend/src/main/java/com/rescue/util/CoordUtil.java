package com.rescue.util;

/**
 * 坐标系转换：高德/腾讯使用的 GCJ-02（火星坐标）与 GPS 原始 WGS-84 互转。
 * 模拟路线来自高德驾车规划（GCJ-02），而救援 APP 拍照上传时带的是手机 GPS 原始坐标（coordType=wgs84），
 * 两者在国内相差数百米，上报前需转换。
 * <p>
 * 所有方法的入参/返回均为 {lon, lat}（经度在前）。境外坐标不做偏移，原样返回。
 */
public final class CoordUtil {

    private static final double A = 6378245.0;                  // 克拉索夫斯基椭球长半轴
    private static final double EE = 0.00669342162296594323;    // 偏心率平方
    /** 反算迭代收敛阈值（度），约 1 厘米 */
    private static final double EPS = 1e-9;
    private static final int MAX_ITER = 20;

    private CoordUtil() {}

    public static boolean outOfChina(double lon, double lat) {
        return lon < 72.004 || lon > 137.8347 || lat < 0.8293 || lat > 55.8271;
    }

    /** WGS-84 → GCJ-02（正算，精确） */
    public static double[] wgs84ToGcj02(double lon, double lat) {
        if (outOfChina(lon, lat)) return new double[]{lon, lat};
        double dLat = transformLat(lon - 105.0, lat - 35.0);
        double dLon = transformLon(lon - 105.0, lat - 35.0);
        double radLat = lat / 180.0 * Math.PI;
        double magic = Math.sin(radLat);
        magic = 1 - EE * magic * magic;
        double sqrtMagic = Math.sqrt(magic);
        dLat = (dLat * 180.0) / ((A * (1 - EE)) / (magic * sqrtMagic) * Math.PI);
        dLon = (dLon * 180.0) / (A / sqrtMagic * Math.cos(radLat) * Math.PI);
        return new double[]{lon + dLon, lat + dLat};
    }

    /** GCJ-02 → WGS-84（迭代反算，误差 < 1 厘米） */
    public static double[] gcj02ToWgs84(double lon, double lat) {
        if (outOfChina(lon, lat)) return new double[]{lon, lat};
        double wLon = lon, wLat = lat;
        for (int i = 0; i < MAX_ITER; i++) {
            double[] g = wgs84ToGcj02(wLon, wLat);
            double dLon = g[0] - lon, dLat = g[1] - lat;
            wLon -= dLon;
            wLat -= dLat;
            if (Math.abs(dLon) < EPS && Math.abs(dLat) < EPS) break;
        }
        return new double[]{wLon, wLat};
    }

    private static double transformLat(double x, double y) {
        double ret = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * Math.sqrt(Math.abs(x));
        ret += (20.0 * Math.sin(6.0 * x * Math.PI) + 20.0 * Math.sin(2.0 * x * Math.PI)) * 2.0 / 3.0;
        ret += (20.0 * Math.sin(y * Math.PI) + 40.0 * Math.sin(y / 3.0 * Math.PI)) * 2.0 / 3.0;
        ret += (160.0 * Math.sin(y / 12.0 * Math.PI) + 320 * Math.sin(y * Math.PI / 30.0)) * 2.0 / 3.0;
        return ret;
    }

    private static double transformLon(double x, double y) {
        double ret = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * Math.sqrt(Math.abs(x));
        ret += (20.0 * Math.sin(6.0 * x * Math.PI) + 20.0 * Math.sin(2.0 * x * Math.PI)) * 2.0 / 3.0;
        ret += (20.0 * Math.sin(x * Math.PI) + 40.0 * Math.sin(x / 3.0 * Math.PI)) * 2.0 / 3.0;
        ret += (150.0 * Math.sin(x / 12.0 * Math.PI) + 300.0 * Math.sin(x / 30.0 * Math.PI)) * 2.0 / 3.0;
        return ret;
    }
}
