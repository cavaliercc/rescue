package com.rescue.controller;

import com.rescue.dto.ApiResponse;
import com.rescue.service.SavedRouteStore;
import com.rescue.service.SavedRouteStore.Point;
import com.rescue.service.SavedRouteStore.SavedRoute;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/routes")
public class RoutesController {

    private final SavedRouteStore store;

    public RoutesController(SavedRouteStore store) {
        this.store = store;
    }

    @GetMapping("/list")
    public ApiResponse<List<SavedRoute>> list() {
        return ApiResponse.ok(store.list());
    }

    @PostMapping("/save")
    public ApiResponse<Map<String, String>> save(@RequestBody SavedRoute body) {
        if (blank(body.name())) return ApiResponse.fail("请输入路线名称");
        if (noCoord(body.origin()) || noCoord(body.destination())) return ApiResponse.fail("起点和终点都要有坐标");
        String routeId = "R_" + System.currentTimeMillis();
        store.add(new SavedRoute(routeId, body.name().trim(), body.origin(), body.destination()));
        return ApiResponse.ok(Map.of("routeId", routeId));
    }

    @DeleteMapping("/{routeId}")
    public ApiResponse<Void> delete(@PathVariable String routeId) {
        store.delete(routeId);
        return ApiResponse.ok(null);
    }

    private static boolean noCoord(Point p) {
        return p == null || blank(p.lon()) || blank(p.lat());
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
