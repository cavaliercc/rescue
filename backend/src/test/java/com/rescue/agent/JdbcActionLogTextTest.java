package com.rescue.agent;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class JdbcActionLogTextTest {

    @Test
    void oneLineIsTheErrorOrTheLastResultLine() {
        assertEquals("订单已取消", JdbcActionLog.oneLine("订单已取消", "✓ a\n✓ b"));
        assertEquals("客户核算员结算收入 → 支出 已结算（3），收入 已结算（3）",
                JdbcActionLog.oneLine(null, "✓ 供应商核算员提交支出\n✓ 客户核算员结算收入 → 支出 已结算（3），收入 已结算（3）\n"));
        assertEquals("跑完：成功 2 单，失败 0 单", JdbcActionLog.oneLine("", "✓ A（胡伟）\n· B（陈）：x\n跑完：成功 2 单，失败 0 单"));
        assertEquals("", JdbcActionLog.oneLine(null, null));
    }
}
