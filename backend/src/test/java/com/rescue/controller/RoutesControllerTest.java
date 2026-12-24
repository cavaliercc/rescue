package com.rescue.controller;

import com.rescue.service.SavedRouteStore;
import com.rescue.service.SavedRouteStore.Point;
import com.rescue.service.SavedRouteStore.SavedRoute;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class RoutesControllerTest {

    private static final Point A = new Point("甲", "118.786500", "32.041800"), B = new Point("乙", "118.793500", "32.042200");
    private final SavedRouteStore store = mock(SavedRouteStore.class);
    private final RoutesController routes = new RoutesController(store);

    @Test
    void savesUnderANewIdWithCoordinatesUntouched() {
        var r = routes.save(new SavedRoute(null, " 甲到乙 ", A, B));
        String id = r.getData().get("routeId");
        assertThat(id).startsWith("R_");
        verify(store).add(new SavedRoute(id, "甲到乙", A, B));
    }

    @Test
    void refusesRoutesThatCouldNotBeLoadedBack() {
        assertThat(routes.save(new SavedRoute(null, " ", A, B)).getMsg()).contains("名称");
        assertThat(routes.save(new SavedRoute(null, "x", null, B)).getMsg()).contains("坐标");
        assertThat(routes.save(new SavedRoute(null, "x", A, new Point("乙", "118.7", ""))).getMsg()).contains("坐标");
        verify(store, never()).add(any());
    }
}
