package com.rescue.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExternalRetCodeTest {

    @Test
    void treatsObservedSuccessCodesAsSuccess() {
        assertTrue(ExternalRetCode.isSuccess(1));      // Operate Successful!
        assertTrue(ExternalRetCode.isSuccess("1"));
        assertTrue(ExternalRetCode.isSuccess(0));
    }

    @Test
    void treatsPositiveErrorCodesAsFailure() {
        // 实际遇到过：jisArrive 返回 10001「任务状态已变更，请刷新列表」，
        // 旧的「>= 0 即成功」把它当成功，导致 arrived 被误置为 true。
        assertFalse(ExternalRetCode.isSuccess(10001));
        assertFalse(ExternalRetCode.isSuccess("10001"));
        assertFalse(ExternalRetCode.isSuccess(2));
    }

    @Test
    void treatsNegativeAndUnparsableAsFailure() {
        assertFalse(ExternalRetCode.isSuccess(-1));
        assertFalse(ExternalRetCode.isSuccess(null));
        assertFalse(ExternalRetCode.isSuccess("abc"));
    }
}
