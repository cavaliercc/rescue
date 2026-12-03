package com.rescue.agent;

import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalAuthController.Account;
import com.rescue.controller.ExternalAuthController.AccountRoles;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 2026-12-03 平台上两个账号的真实模块：kefugm 只有坐席，admin 有监管 / 核算员没有坐席 */
class PlatformAccountsTest {

    private ExternalAuthController auth;

    @BeforeEach
    void setUp() {
        auth = mock(ExternalAuthController.class);
        when(auth.csLoginName()).thenReturn("kefugm@1000");
        when(auth.adminLoginName()).thenReturn("admin@1000");
    }

    private void real() {
        when(auth.rolesOf(Account.CS)).thenReturn(new AccountRoles(Account.CS, "kefugm@1000",
                Set.of("1001", "100101", "109936"), List.of("(迪迪客服)客服岗")));
        when(auth.rolesOf(Account.ADMIN)).thenReturn(new AccountRoles(Account.ADMIN, "admin@1000",
                Set.of("1001", "100102", "100103", "100111"), List.of("(迪迪)系统管理员")));
    }

    @Test
    void withTheRealAccountsEveryOperationLandsOnTheDefaultAccount() {
        real();
        PlatformAccounts.Pick audit = PlatformAccounts.pick(auth, PlatformAccounts.audit(), Account.ADMIN, Account.CS);
        assertEquals(Account.ADMIN, audit.account());
        assertNull(audit.note());
        assertEquals(Account.CS, PlatformAccounts.pick(auth, PlatformAccounts.duty(20), Account.CS, Account.ADMIN).account());
        assertEquals(Account.CS, PlatformAccounts.pick(auth, PlatformAccounts.respond(true, 25), Account.CS, Account.ADMIN).account());
    }

    @Test
    void aCustomerServiceAccountWithoutTheSeatRoleHandsOverToTheAdmin() {
        when(auth.rolesOf(Account.CS)).thenReturn(new AccountRoles(Account.CS, "kefugm@1000", Set.of("1001"), List.of("只读")));
        when(auth.rolesOf(Account.ADMIN)).thenReturn(new AccountRoles(Account.ADMIN, "admin@1000",
                Set.of("100102", "100111"), List.of("系统管理员")));

        PlatformAccounts.Pick p = PlatformAccounts.pick(auth, PlatformAccounts.respond(true, 25), Account.CS, Account.ADMIN);
        assertEquals(Account.ADMIN, p.account());
        assertEquals("admin@1000", p.loginName());
        assertTrue(p.note().contains("默认账号 kefugm@1000（只读） 没有响应异常"), p.note());
        assertTrue(p.note().contains("改用 admin@1000（系统管理员）"), p.note());
    }

    @Test
    void aSupervisorOnlyWritesDutyRecordsOnFinishedOrders() {
        when(auth.rolesOf(Account.CS)).thenReturn(new AccountRoles(Account.CS, "kefugm@1000", Set.of("1001"), List.of()));
        when(auth.rolesOf(Account.ADMIN)).thenReturn(new AccountRoles(Account.ADMIN, "admin@1000", Set.of("100102"), List.of()));

        assertThrows(IllegalStateException.class,
                () -> PlatformAccounts.pick(auth, PlatformAccounts.duty(25), Account.CS, Account.ADMIN));
        assertEquals(Account.ADMIN, PlatformAccounts.pick(auth, PlatformAccounts.duty(36), Account.CS, Account.ADMIN).account());
        // 响应特殊异常不写值班记录，监管员就够
        assertEquals(Account.ADMIN, PlatformAccounts.pick(auth, PlatformAccounts.respond(false, 25), Account.CS, Account.ADMIN).account());
        assertThrows(IllegalStateException.class,
                () -> PlatformAccounts.pick(auth, PlatformAccounts.respond(true, 25), Account.CS, Account.ADMIN));
    }

    @Test
    void unreadableRolesAreNotTreatedAsMissingOnes() {
        // 读不到默认账号的角色：照用，交给平台
        PlatformAccounts.Pick p = PlatformAccounts.pick(auth, PlatformAccounts.audit(), Account.ADMIN, Account.CS);
        assertEquals(Account.ADMIN, p.account());
        assertTrue(p.unchecked());
        assertNull(p.note());

        // 默认账号确实没有、另一个读不到：换过去，并说明没核对
        when(auth.rolesOf(Account.ADMIN)).thenReturn(new AccountRoles(Account.ADMIN, "admin@1000", Set.of("100102"), List.of()));
        PlatformAccounts.Pick q = PlatformAccounts.pick(auth, PlatformAccounts.audit(), Account.ADMIN, Account.CS);
        assertEquals(Account.CS, q.account());
        assertTrue(q.note().contains("未能读取它的角色"), q.note());
    }
}
