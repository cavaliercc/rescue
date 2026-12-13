package com.rescue.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class CoordUtilTest {

    /** 两点间近似距离（米） */
    public static double meters(double lon1, double lat1, double lon2, double lat2) {
        double dy = (lat2 - lat1) * 111_320.0;
        double dx = (lon2 - lon1) * 111_320.0 * Math.cos(Math.toRadians((lat1 + lat2) / 2));
        return Math.hypot(dx, dy);
    }

    @Test
    void gcjToWgsRoundTripWithinOneCentimeter() {
        // APP 日志里技师在南京的 WGS-84 坐标
        double lon = 118.77117896483469, lat = 31.976909919617867;
        double[] gcj = CoordUtil.wgs84ToGcj02(lon, lat);
        double[] back = CoordUtil.gcj02ToWgs84(gcj[0], gcj[1]);
        assertTrue(meters(lon, lat, back[0], back[1]) < 0.01, "反算误差应 < 1cm");
    }

    @Test
    void nanjingOffsetIsHundredsOfMeters() {
        double[] gcj = CoordUtil.wgs84ToGcj02(118.7711, 31.9769);
        double d = meters(118.7711, 31.9769, gcj[0], gcj[1]);
        assertTrue(d > 300 && d < 800, "南京 GCJ 偏移应为数百米，实际 " + d);
        // GCJ 相对 WGS 在南京是往东南偏
        assertTrue(gcj[0] > 118.7711);
        assertTrue(gcj[1] < 31.9769);
    }

    @Test
    void outOfChinaUnchanged() {
        double[] r = CoordUtil.gcj02ToWgs84(-122.4194, 37.7749);
        assertEquals(-122.4194, r[0]);
        assertEquals(37.7749, r[1]);
    }
}
