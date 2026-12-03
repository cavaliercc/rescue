package com.rescue.agent;

import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalAuthController.Account;
import com.rescue.controller.ExternalAuthController.AccountRoles;
import com.rescue.controller.ExternalCaller;
import com.rescue.dto.ApiResponse;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * 需要平台角色的写操作（核算审核 / 响应异常 / 新增值班记录）在预检时挑账号。
 *
 * <p>平台按登录返回的 {@code user.moduleIdList} 控制这些按钮（v3.0 {@code useRoleAuthority}）：
 * 100101 坐席、100102 监管员、100103 核算经理、100111 核算员。默认账号没有所需模块时，
 * 换另一个已配置、有这个模块的账号，确认卡写明换了谁；都没有就在预检拒绝，说清缺什么。
 * 读不到角色（登录失败 / 响应里没有 moduleIdList）的账号不算没权限——照用，交给平台判断。</p>
 *
 * <p>2026-12-03 实测：kefugm@1000（(迪迪客服)客服岗）有 100101，没有 100102 / 100111；
 * admin@1000（(迪迪)系统管理员）有 100102 / 100103 / 100111，没有 100101。</p>
 */
@Slf4j
public final class PlatformAccounts {

    static final String ZUOXI = "100101";
    static final String JIANGUAN = "100102";
    static final String HESUAN = "100111";

    static final Map<String, String> MODULE_NAMES = Map.of(
            ZUOXI, "坐席（代理商客服）",
            JIANGUAN, "代理商监管员（客服经理）",
            HESUAN, "代理商核算员");

    private PlatformAccounts() {
    }

    /** 一项操作要什么权限：{@code requirement} 给人看，{@code ok} 拿模块号判断 */
    public record Need(String action, String requirement, Predicate<Set<String>> ok) {
    }

    /** 选中的账号；{@code note} 非空 = 换了账号（写进确认卡），{@code unchecked} = 没读到角色、没核对 */
    public record Pick(Account account, String loginName, String note, boolean unchecked) {
        public String operatorLine() {
            return loginName + (note == null ? "" : "（" + note + "）");
        }
    }

    /** 核算审核：提交审核 / 改核算状态都要核算员（v3.0 case-account-info show_submit_forplat / show_editAccountStatus） */
    static Need audit() {
        return new Need("核算审核", "「" + MODULE_NAMES.get(HESUAN) + "」（" + HESUAN + "）", m -> m.contains(HESUAN));
    }

    /** 响应异常：坐席工作台，坐席或监管员（监管员的工作台里嵌着坐席工作台） */
    static Need respond(boolean writesDuty, int caseStatus) {
        if (!writesDuty) {
            return new Need("响应异常", "「" + MODULE_NAMES.get(ZUOXI) + "」（" + ZUOXI + "）或「"
                    + MODULE_NAMES.get(JIANGUAN) + "」（" + JIANGUAN + "）",
                    m -> m.contains(ZUOXI) || m.contains(JIANGUAN));
        }
        // 普通异常响应还要写一条值班记录，账号得两样都能做
        Need duty = duty(caseStatus);
        return new Need("响应异常（含写值班记录）", "「" + MODULE_NAMES.get(ZUOXI) + "」（" + ZUOXI + "），或「"
                + MODULE_NAMES.get(JIANGUAN) + "」（" + JIANGUAN + "）且能写值班记录",
                m -> (m.contains(ZUOXI) || m.contains(JIANGUAN)) && duty.ok().test(m));
    }

    /** 新增值班记录：坐席 / 核算员，或监管员但订单已完成（v3.0 flow-info 新增值班记录按钮） */
    static Need duty(int caseStatus) {
        boolean finished = caseStatus >= 36;
        return new Need("新增值班记录", "「" + MODULE_NAMES.get(ZUOXI) + "」（" + ZUOXI + "）、「"
                + MODULE_NAMES.get(HESUAN) + "」（" + HESUAN + "），或订单已完成时的「"
                + MODULE_NAMES.get(JIANGUAN) + "」（" + JIANGUAN + "）",
                m -> m.contains(ZUOXI) || m.contains(HESUAN) || (finished && m.contains(JIANGUAN)));
    }

    /**
     * 按 {@code order} 的顺序挑第一个有权限的账号（第一个是默认账号）。读不到角色的账号当「可能有」，
     * 轮到它就用它（不核对，交给平台）。
     */
    static Pick pick(ExternalAuthController auth, Need need, Account... order) {
        List<AccountRoles> lacking = new ArrayList<>();
        for (Account a : order) {
            AccountRoles r = auth.rolesOf(a);
            boolean unchecked = r == null;
            if (!unchecked && !need.ok().test(r.modules())) {
                lacking.add(r);
                continue;
            }
            String name = unchecked ? loginName(auth, a) : r.loginName();
            String note = null;
            if (!lacking.isEmpty()) {
                note = "默认账号 " + lacking.get(0).label() + " 没有" + need.action() + "要的"
                        + need.requirement() + "，改用 " + (unchecked ? name + "（未能读取它的角色）" : r.label());
                log.info("[agent] {}：{}", need.action(), note);
            } else if (unchecked) {
                log.info("[agent] {}：读不到 {} 的角色，照用，由平台判断权限", need.action(), name);
            }
            return new Pick(a, name, note, unchecked);
        }
        StringBuilder sb = new StringBuilder("配置的平台账号都没有" + need.action() + "要的权限（需要 " + need.requirement() + "）：");
        for (int i = 0; i < lacking.size(); i++) {
            if (i > 0) sb.append("；");
            sb.append(lacking.get(i).label()).append(" 没有");
        }
        sb.append("。请在平台上给其中一个账号加上对应角色，或用 EXTERNAL_RESCUE_CS_LOGIN_NAME / "
                + "EXTERNAL_RESCUE_ADMIN_LOGIN_NAME（及密码）换成有该角色的账号");
        throw new IllegalStateException(sb.toString());
    }

    static String loginName(ExternalAuthController auth, Account a) {
        return a == Account.CS ? auth.csLoginName() : auth.adminLoginName();
    }

    static String acctId(ExternalAuthController auth, Account a) {
        return a == Account.CS ? auth.getCsAcctId() : auth.getAdminAcctId();
    }

    static <T> ApiResponse<T> call(ExternalCaller caller, Account a, String label, ExternalCaller.Attempt<T> attempt) {
        return a == Account.CS ? caller.callAsCustomerService(label, attempt) : caller.callAsAdmin(label, attempt);
    }
}
