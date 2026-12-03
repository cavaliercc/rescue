package com.rescue.service;

import com.rescue.controller.ExternalAuthController;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KefuInterveneTest {

    private final ExternalRescueApiService api = mock(ExternalRescueApiService.class);
    private final ExternalAuthController auth = mock(ExternalAuthController.class);
    private final CaseFileService files = mock(CaseFileService.class);
    private final KefuIntervene kefu = new KefuIntervene(api, auth);

    KefuInterveneTest() {
        kefu.setCaseFiles(files);
        kefu.setLiveImageGapMs(0);
    }

    @Test
    void goesOutWithTheCustomerServiceTokenAndRetriesOnceWhenItIsRejected() {
        when(auth.getCsToken(false)).thenReturn("old");
        when(auth.getCsToken(true)).thenReturn("new");
        when(api.intervene("jisArrive", "C1", "W1", "old", null)).thenThrow(new RuntimeException("外部接口返回错误 [-999]: 无效的token凭证"));
        when(api.intervene("jisArrive", "C1", "W1", "new", null)).thenReturn(Map.of("retCode", 1));

        kefu.step("jisArrive", "C1", "W1");

        verify(api).intervene("jisArrive", "C1", "W1", "new", null);
    }

    @Test
    void stepsGoOutWithTheAdminAccountWhenOnlyItIsASeat() {
        when(auth.csLoginName()).thenReturn("kefugm@1000");
        when(auth.adminLoginName()).thenReturn("admin@1000");
        when(auth.rolesOf(ExternalAuthController.Account.CS)).thenReturn(new ExternalAuthController.AccountRoles(
                ExternalAuthController.Account.CS, "kefugm@1000", java.util.Set.of("1001"), java.util.List.of()));
        when(auth.rolesOf(ExternalAuthController.Account.ADMIN)).thenReturn(new ExternalAuthController.AccountRoles(
                ExternalAuthController.Account.ADMIN, "admin@1000", java.util.Set.of("100101"), java.util.List.of()));
        when(auth.getAdminToken(false)).thenReturn("adm");
        when(api.intervene("jisSign", "C1", "W1", "adm", null)).thenReturn(Map.of("retCode", 1));

        kefu.step("jisSign", "C1", "W1");

        verify(api).intervene("jisSign", "C1", "W1", "adm", null);
    }

    @Test
    void platformRefusalsAreNotRetriedAndBadInputIsRejected() {
        when(auth.getCsToken(false)).thenReturn("tok");
        when(api.intervene("jisSign", "C1", "W1", "tok", null)).thenThrow(new RuntimeException("外部接口返回错误 [10001]: 任务状态已变更"));

        assertThrows(RuntimeException.class, () -> kefu.step("jisSign", "C1", "W1"));
        verify(auth, never()).getCsToken(true);
        assertThrows(IllegalArgumentException.class, () -> kefu.step("jisBack", "C1", "W1"));
        assertThrows(IllegalStateException.class, () -> kefu.step("jisSign", "C1", ""));
        verify(api, times(1)).intervene(anyString(), anyString(), anyString(), anyString(), any());
        verify(files, never()).uploadLiveImage(anyString(), anyString(), anyString());
    }

    @Test
    @SuppressWarnings("unchecked")
    void aPiccArriveUploadsTheScenePhotoFirstThenArrivesWithItsTimeAndPlace() {
        when(auth.getCsToken(false)).thenReturn("tok");
        when(api.intervene("jisArrive", "C1", "W1", "tok", null))
                .thenThrow(new RuntimeException("外部接口返回错误 [-1]: 没有现场照片，不允许进行到达操作"));
        when(files.uploadLiveImage("C1", "W1", "tok"))
                .thenReturn(new CaseFileService.LiveSpot("118.7", "32.0", "江苏省南京市建邺区某路", "2026-12-03 10:00:00"));

        kefu.step("jisArrive", "C1", "W1");

        var seq = inOrder(api, files);
        seq.verify(api).intervene("jisArrive", "C1", "W1", "tok", null);
        seq.verify(files).uploadLiveImage("C1", "W1", "tok");
        var captor = org.mockito.ArgumentCaptor.forClass(Map.class);
        seq.verify(api).intervene(eq("jisArrive"), eq("C1"), eq("W1"), eq("tok"), captor.capture());
        assertEquals(Map.of("handleTime", "2026-12-03 10:00:00", "rescueRealAddressLon", "118.7",
                "rescueRealAddressLat", "32.0", "rescueRealAddress", "江苏省南京市建邺区某路"), captor.getValue());
    }

    @Test
    void aDesignatedDriverOrderCompletesWithItsMileageOthersWithout() {
        when(auth.getCsToken(false)).thenReturn("tok");
        when(files.orderDetail("DJ", "tok")).thenReturn(Map.of("rescueType", 9));
        when(files.orderDetail("GZ", "tok")).thenReturn(Map.of("rescueType", 1));

        kefu.step("jisComplete", "DJ", "W1", 12.34);
        kefu.step("jisComplete", "GZ", "W2", 12.34);

        verify(api).intervene("jisComplete", "DJ", "W1", "tok", Map.of("transferVehicleGpsKm", "12.3"));
        verify(api).intervene(eq("jisComplete"), eq("GZ"), eq("W2"), eq("tok"), isNull());
    }
}
