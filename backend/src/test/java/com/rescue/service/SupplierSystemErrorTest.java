package com.rescue.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class SupplierSystemErrorTest {

    @Test
    void theLongPlatformTextBecomesOneSentence() {
        String raw = "外部接口返回错误 [-1]: 对接供应商系统接口派单失败\n404 Not Found: \"{\"timestamp\":\"2026-12-01\",\"status\":404,"
                + "\"path\":\"/api/v3/DidiSos/rescueNewCase\"}\" http://106.12.75.33:8099/api/v3/DidiSos/rescueNewCase <html>nginx/1.20</html>";
        assertEquals("派单给救援公司 2114 失败：这家公司接的是自己的系统，平台派单时要先调它的接口，对方接口 106.12.75.33:8099 返回 404，"
                        + "所以派不过去。这是对方系统的问题，换一家救援公司（比如 1057）再派。",
                ExternalRescueApiService.explainSupplierSystem(raw, "派单给救援公司 2114"));
    }

    @Test
    void withoutDetailsItStillExplains() {
        assertEquals("派单给救援公司 9 失败：这家公司接的是自己的系统，平台派单时要先调它的接口，对方接口调用失败，"
                        + "所以派不过去。这是对方系统的问题，换一家救援公司（比如 1057）再派。",
                ExternalRescueApiService.explainSupplierSystem("[-1]: 对接供应商系统接口派单失败", "派单给救援公司 9"));
    }

    @Test
    void otherErrorsAreLeftAlone() {
        assertNull(ExternalRescueApiService.explainSupplierSystem("外部接口返回错误 [-1]: 订单状态不允许派单", "派单"));
        assertNull(ExternalRescueApiService.explainSupplierSystem(null, "派单"));
    }
}
