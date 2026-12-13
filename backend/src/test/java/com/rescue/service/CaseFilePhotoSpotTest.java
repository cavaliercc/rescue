package com.rescue.service;

import com.rescue.util.CoordUtil;
import com.rescue.util.CoordUtilTest;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class CaseFilePhotoSpotTest {

    @Test
    void routeGcjPointBecomesWgs84WithinJitter() {
        Random rnd = new Random(7);
        // APP 日志里南京的 WGS-84 坐标，先转成路线上的高德坐标
        double wLon = 118.77117896483469, wLat = 31.976909919617867;
        double[] gcj = CoordUtil.wgs84ToGcj02(wLon, wLat);
        for (int i = 0; i < 200; i++) {
            CaseFileService.PhotoSpot s = CaseFileService.toPhotoWgs84(
                    new CaseFileService.PhotoSpot(String.valueOf(gcj[0]), String.valueOf(gcj[1])), rnd);
            double d = CoordUtilTest.meters(wLon, wLat, Double.parseDouble(s.lon()), Double.parseDouble(s.lat()));
            assertTrue(d <= 3.01, "应落在真实 WGS-84 点 3 米内，实际 " + d);
        }
    }

    @Test
    void unparsableSpotReturnedAsIs() {
        CaseFileService.PhotoSpot bad = new CaseFileService.PhotoSpot("", "abc");
        assertSame(bad, CaseFileService.toPhotoWgs84(bad, new Random()));
    }
}
