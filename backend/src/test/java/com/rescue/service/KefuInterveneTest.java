package com.rescue.service;

import com.rescue.controller.ExternalAuthController;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KefuInterveneTest {

    private final ExternalRescueApiService api = mock(ExternalRescueApiService.class);
    private final ExternalAuthController auth = mock(ExternalAuthController.class);
    private final KefuIntervene kefu = new KefuIntervene(api, auth);

    @Test
    void goesOutWithTheCustomerServiceTokenAndRetriesOnceWhenItIsRejected() {
        when(auth.getCsToken(false)).thenReturn("old");
        when(auth.getCsToken(true)).thenReturn("new");
        when(api.intervene("jisArrive", "C1", "W1", "old")).thenThrow(new RuntimeException("外部接口返回错误 [-999]: 无效的token凭证"));
        when(api.intervene("jisArrive", "C1", "W1", "new")).thenReturn(Map.of("retCode", 1));

        kefu.step("jisArrive", "C1", "W1");

        verify(api).intervene("jisArrive", "C1", "W1", "new");
    }

    @Test
    void platformRefusalsAreNotRetriedAndBadInputIsRejected() {
        when(auth.getCsToken(false)).thenReturn("tok");
        when(api.intervene("jisSign", "C1", "W1", "tok")).thenThrow(new RuntimeException("外部接口返回错误 [10001]: 任务状态已变更"));

        assertThrows(RuntimeException.class, () -> kefu.step("jisSign", "C1", "W1"));
        verify(auth, never()).getCsToken(true);
        assertThrows(IllegalArgumentException.class, () -> kefu.step("jisBack", "C1", "W1"));
        assertThrows(IllegalStateException.class, () -> kefu.step("jisSign", "C1", ""));
        verify(api, never()).intervene(org.mockito.ArgumentMatchers.eq("jisBack"), anyString(), anyString(), anyString());
        verify(api, org.mockito.Mockito.times(1)).intervene(anyString(), anyString(), anyString(), anyString());
    }
}
