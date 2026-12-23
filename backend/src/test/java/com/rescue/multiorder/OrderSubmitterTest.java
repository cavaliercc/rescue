package com.rescue.multiorder;

import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalOrderController;
import com.rescue.dto.ApiResponse;
import com.rescue.multiorder.OrderSubmitter.Outcome;
import com.rescue.multiorder.OrderSubmitter.Result;
import com.rescue.util.PlatformTime;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 其余情形（认回单号、认不准、平台没反应…）在 {@link MultiOrderServiceTest} */
class OrderSubmitterTest {

    private static final Map<String, Object> BODY = Map.of("caseFromOrgId", 4098, "vehNo", "苏A12345", "userPhone", 13800000000L,
            "rescueAddress", "南京南站");

    private final ExternalOrderController orders = mock(ExternalOrderController.class);
    private final ExternalAuthController auth = mock(ExternalAuthController.class);
    private final OrderSubmitter submitter = new OrderSubmitter(orders, auth, 1);

    @Test
    void looksForTheOrderBySourcePlateAndDate() {
        LocalDate since = LocalDate.now(PlatformTime.ZONE).minusDays(3);
        when(orders.queryOrderManage(anyMap())).thenReturn(ApiResponse.ok(Map.of("list",
                List.of(Map.of("caseId", "777", "vehNo", "苏A12345", "rescueAddress", "南京南站")))));

        assertEquals(new Outcome(Result.BUILT, "777", "平台没返回结果，按车牌查到已经建成"), submitter.lookUp(BODY, since, Set.of(), "读超时"));

        ArgumentCaptor<Map<String, Object>> q = ArgumentCaptor.captor();
        verify(orders).queryOrderManage(q.capture());
        assertEquals("苏A12345", q.getValue().get("vehNo"), "来源单多时，不带车牌会只看到前 200 单");
        assertEquals(4098, q.getValue().get("caseFromOrgId"));
        assertEquals(since.toString(), q.getValue().get("beginDate"));
        assertEquals(LocalDate.now(PlatformTime.ZONE).toString(), q.getValue().get("endDate"));
    }

    @Test
    void anythingThatWasNeverSentIsNotLookedUp() {
        when(orders.createOrder(anyMap(), any())).thenReturn(ApiResponse.fail(ExternalOrderController.NOT_SENT, "连不上"));
        assertEquals(new Outcome(Result.NOT_SENT, null, "连不上"), submitter.submit(BODY, LocalDate.now(), Set.of()));

        when(auth.getCachedToken()).thenThrow(new IllegalStateException("账号被停用"));
        Outcome o = submitter.submit(BODY, LocalDate.now(), Set.of());
        assertEquals(Result.NOT_SENT, o.result());
        assertTrue(o.message().contains("账号被停用"));
        verify(orders, never()).queryOrderManage(any());
    }
}
