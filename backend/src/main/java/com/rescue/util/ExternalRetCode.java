package com.rescue.util;

/**
 * 外部 SOS 平台的 retCode 判定。
 *
 * 实测：成功一律是 retCode=1（retMsg=Operate Successful!），业务失败是 -1；
 * 但也出现过 retCode=10001「任务状态已变更，请刷新列表」这类**正数错误码**，
 * 所以不能沿用「>= 0 即成功」——那会把失败当成功，让自动技师流程带着错误状态继续往下走。
 */
public final class ExternalRetCode {

    private ExternalRetCode() {
    }

    public static boolean isSuccess(Object retCode) {
        if (retCode == null) return false;
        try {
            int code = Integer.parseInt(String.valueOf(retCode).trim());
            return code == 0 || code == 1;
        } catch (NumberFormatException e) {
            return false;
        }
    }
}
