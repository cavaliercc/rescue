package com.rescue.agent;

import com.rescue.controller.ExternalAuthController;
import com.rescue.controller.ExternalCaller;
import com.rescue.dto.ApiResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 核算链上救援公司 / 客户那两头的账号（{@code external.rescue.cost-accounts} ← {@code EXTERNAL_RESCUE_COST_ACCOUNTS}，
 * {@code 账号:密码;账号:密码}）。不用写机构：登录返回的 {@code user.acctOrg.id} 就是，角色看 {@code moduleIdList}
 * ——供应商核算员 200103（v3.0 isProviderHesuan），客户核算员 3005（isCustomerHesuan）。
 */
@Slf4j
@Component
public class CostAccounts {

    public static final String PROVIDER_HESUAN = "200103";
    public static final String CUSTOMER_HESUAN = "3005";

    private final ExternalAuthController auth;
    private final String raw;

    @Autowired
    public CostAccounts(ExternalAuthController auth, @Value("${external.rescue.cost-accounts:}") String raw) {
        this.auth = auth;
        this.raw = raw == null ? "" : raw;
    }

    /** 登录后的账号：所属机构 + 角色 */
    public record Account(String loginName, String password, long orgId, String orgName, String acctId,
                          String realName, Set<String> modules) {
        public String label() {
            return loginName + (realName.isBlank() ? "" : "（" + realName + "）");
        }
    }

    record Entry(String loginName, String password) {
    }

    List<Entry> entries() {
        List<Entry> out = new ArrayList<>();
        for (String part : raw.split(";")) {
            int i = part.indexOf(':');
            if (i <= 0) continue;
            String name = part.substring(0, i).trim();
            String pwd = part.substring(i + 1).trim();
            if (!name.isEmpty() && !pwd.isEmpty() && out.stream().noneMatch(e -> e.loginName().equals(name))) {
                out.add(new Entry(name, pwd));
            }
        }
        return out;
    }

    /** 配置里的账号名（给提示用） */
    public List<String> loginNames() {
        return entries().stream().map(Entry::loginName).toList();
    }

    /** 机构 {@code orgId} 里有 {@code module} 角色的账号；没有返回 null */
    public Account find(long orgId, String module) {
        for (Entry e : entries()) {
            Account a = resolve(e, false);
            if (a != null && a.orgId() == orgId && a.modules().contains(module)) return a;
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private Account resolve(Entry e, boolean force) {
        Map<String, Object> login;
        try {
            login = auth.cachedLogin(e.loginName(), e.password(), force);
        } catch (RuntimeException ex) {
            log.warn("[cost] 账号 {} 登录失败: {}", e.loginName(), ex.getMessage());
            return null;
        }
        if (login == null || !(login.get("user") instanceof Map<?, ?> u)) return null;
        if (!(u.get("acctOrg") instanceof Map<?, ?> org) || org.get("id") == null) return null;
        long orgId;
        try {
            orgId = Long.parseLong(String.valueOf(org.get("id")).trim());
        } catch (NumberFormatException ex) {
            return null;
        }
        Set<String> modules = new LinkedHashSet<>();
        if (u.get("moduleIdList") instanceof Collection<?> mods) {
            for (Object m : mods) if (m != null) modules.add(String.valueOf(m).trim());
        }
        Object acctId = u.get("acctId") != null ? u.get("acctId") : u.get("id");
        return new Account(e.loginName(), e.password(), orgId, Objects.toString(org.get("name"), ""),
                acctId == null ? "" : String.valueOf(acctId), Objects.toString(u.get("realName"), ""), modules);
    }

    /** 用这个账号的令牌调外部；401 重登一次 */
    public <T> ApiResponse<T> call(Account a, String label, ExternalCaller.Attempt<T> attempt) {
        Map<String, Object> login = auth.cachedLogin(a.loginName(), a.password(), false);
        if (login == null) return ApiResponse.fail(a.loginName() + " 登录失败");
        try {
            return attempt.run(String.valueOf(login.get("token")));
        } catch (HttpStatusCodeException e) {
            if (e.getStatusCode().value() != 401) return ApiResponse.fail(label + ": " + e.getMessage());
            Map<String, Object> fresh = auth.cachedLogin(a.loginName(), a.password(), true);
            if (fresh == null) return ApiResponse.fail(a.loginName() + " 重新登录失败");
            try {
                return attempt.run(String.valueOf(fresh.get("token")));
            } catch (Exception ex) {
                return ApiResponse.fail(label + ": " + ex.getMessage());
            }
        } catch (Exception e) {
            return ApiResponse.fail(label + ": " + e.getMessage());
        }
    }
}
