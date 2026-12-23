package com.rescue.service;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestTemplate;

import java.net.URI;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AmapServiceTest {

    private static Map<String, Object> driving(int meters) {
        return Map.of("status", "1", "route", Map.of("paths", List.of(Map.of(
                "distance", String.valueOf(meters), "duration", "600",
                "steps", List.of(Map.of("polyline", "118.70,32.00;118.71,32.01"))))));
    }

    @Test
    void pickDestinationTriesAnotherBearingWhenOneDirectionStaysFarTooShort() {
        RestTemplate http = mock(RestTemplate.class);
        // 第一个方向不管怎么放大都只有 1 km（景区里的路），第二个方向一次就到 5 km
        Deque<Integer> distances = new ArrayDeque<>(List.of(1000, 1000, 1000, 1000, 5100));
        int[] drivingCalls = {0};
        when(http.getForObject(any(URI.class), eq(Map.class))).thenAnswer(inv -> {
            URI uri = inv.getArgument(0);
            if (uri.getPath().contains("direction/driving")) {
                drivingCalls[0]++;
                return driving(distances.isEmpty() ? 5100 : distances.poll());
            }
            return Map.of("status", "1", "regeocode", Map.of("formatted_address", "江苏省南京市某路",
                    "addressComponent", Map.of("adcode", "320102", "province", "江苏省", "city", "南京市")));
        });
        AmapService amap = new AmapService("k", http, new Random(3));

        AmapService.Destination d = amap.pickDestination(new AmapService.Point("118.70", "32.00"), 5);

        assertEquals(5.1, d.km(), 0.001);
        assertEquals(5, drivingCalls[0], "第一个方向 4 次 + 换方向 1 次");
        assertEquals("江苏省南京市某路", d.address());
    }

    /** 目标很近时 0 km 比 3 km 更「接近」，但它是起终点贴到了同一个路口，模拟跑不了 */
    @Test
    void aDestinationThatSnapsToTheSameRoadPointIsNeverPicked() {
        RestTemplate http = mock(RestTemplate.class);
        Deque<Integer> distances = new ArrayDeque<>(List.of(0, 0, 3000));
        when(http.getForObject(any(URI.class), eq(Map.class))).thenAnswer(inv ->
                ((URI) inv.getArgument(0)).getPath().contains("direction/driving")
                        ? driving(distances.isEmpty() ? 0 : distances.poll()) : Map.of("status", "0"));

        AmapService.Destination d = new AmapService("k", http, new Random(3))
                .pickDestination(new AmapService.Point("118.70", "32.00"), 1.2);

        assertEquals(3.0, d.km(), 0.001);
    }

    /** 批量模拟几位技师同时开跑会撞上高德的并发上限：等一下再试就好，不能让那一单失败 */
    @Test
    void hittingTheRateLimitIsRetriedButTheDailyLimitIsNot() {
        RestTemplate http = mock(RestTemplate.class);
        Deque<Object> answers = new ArrayDeque<>(List.of(
                Map.of("status", "0", "info", "CUQPS_HAS_EXCEEDED_THE_LIMIT"),
                Map.of("status", "0", "info", "CUQPS_HAS_EXCEEDED_THE_LIMIT"),
                driving(1700)));
        int[] calls = {0};
        when(http.getForObject(any(URI.class), eq(Map.class))).thenAnswer(inv -> {
            calls[0]++;
            return answers.isEmpty() ? Map.of("status", "0", "info", "DAILY_QUERY_OVER_LIMIT") : answers.poll();
        });
        AmapService amap = new AmapService("k", http, new Random(1));
        AmapService.Point a = new AmapService.Point("118.70", "32.00");

        assertEquals(1700, amap.planDriving(a, a).distanceMeters());
        assertEquals(3, calls[0]);

        IllegalStateException e = org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> amap.planDriving(a, a));
        assertTrue(e.getMessage().contains("今天的调用次数用完了"), e.getMessage());
        assertEquals(4, calls[0], "当天用量超限重试没有用");
    }

    @Test
    void truncateKeepsOnlyTheFirstMetersOfTheRoute() {
        List<AmapService.Point> raw = List.of(
                new AmapService.Point("118.700000", "32.000000"),
                new AmapService.Point("118.750000", "32.000000"),
                new AmapService.Point("118.800000", "32.000000"));
        double total = AmapService.haversine(raw.get(0), raw.get(1)) + AmapService.haversine(raw.get(1), raw.get(2));

        List<AmapService.Point> cut = AmapService.truncate(raw, 6000);

        assertEquals(3, cut.size(), "第一段整段留下，第二段中间插一个截断点");
        double walked = AmapService.haversine(cut.get(0), cut.get(1)) + AmapService.haversine(cut.get(1), cut.get(2));
        assertEquals(6000, walked, 1);
        assertEquals(raw, AmapService.truncate(raw, total + 100), "比全程长就原样返回");
        assertEquals(raw, AmapService.truncate(raw, 0), "0 = 不截");
    }

    @Test
    void districtRefusesAProvinceButAcceptsAMunicipality() {
        RestTemplate http = mock(RestTemplate.class);
        when(http.getForObject(any(URI.class), eq(Map.class))).thenAnswer(inv -> {
            String q = ((URI) inv.getArgument(0)).getQuery();
            if (q.contains("江苏")) {
                return Map.of("status", "1", "districts", List.of(Map.of("name", "江苏省", "adcode", "320000",
                        "center", "118.763232,32.061707", "level", "province")));
            }
            return Map.of("status", "1", "districts", List.of(Map.of("name", "上海市", "adcode", "310000",
                    "center", "121.473667,31.230525", "level", "province")));
        });
        AmapService amap = new AmapService("k", http, new Random(1));

        assertTrue(org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> amap.district("江苏")).getMessage().contains("请说到地市"));
        assertEquals("310000", amap.district("上海").adcode());
    }
}
