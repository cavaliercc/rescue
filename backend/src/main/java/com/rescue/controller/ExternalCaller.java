package com.rescue.controller;
import com.rescue.dto.ApiResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;

import java.net.SocketTimeoutException;

/**
 * 用缓存的坐席令牌调外部平台。令牌被拒（401）时刷新一次再试；
 * 用的是手动填写的令牌时不重试，直接提示去顶栏「令牌」里换（见 {@link ExternalAuthController}）。
 * 订单、车辆、报备配置的代理都走这里，避免各写一遍重试。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ExternalCaller {

    private final ExternalAuthController externalAuthController;

    @FunctionalInterface
    public interface Attempt<T> {
        ApiResponse<T> run(String token) throws Exception;
    }

    private enum Role { OPERATOR, CS, ADMIN }

    public <T> ApiResponse<T> call(String failLabel, Attempt<T> attempt) {
        String token = externalAuthController.getCachedToken();
        if (token == null || token.isBlank()) {
            return ApiResponse.fail(externalAuthController.operatorLoginFailure());
        }
        return run(failLabel, token, Role.OPERATOR, attempt);
    }

    /** 同 {@link #call}，但用客服账号的令牌（整单取消 / 改项目 / 改地址用，见 {@link ExternalAuthController#getCsToken}） */
    public <T> ApiResponse<T> callAsCustomerService(String failLabel, Attempt<T> attempt) {
        String token = externalAuthController.getCsToken(false);
        if (token == null || token.isBlank()) {
            return ApiResponse.fail("客服账号 " + externalAuthController.csLoginName()
                    + " 登录失败，请检查 EXTERNAL_RESCUE_CS_LOGIN_NAME / EXTERNAL_RESCUE_CS_PASSWORD");
        }
        return run(failLabel, token, Role.CS, attempt);
    }

    /** 同 {@link #call}，但用管理员/核算账号（默认 admin@1000）的令牌（审核流程 audit_order 用） */
    public <T> ApiResponse<T> callAsAdmin(String failLabel, Attempt<T> attempt) {
        String token = externalAuthController.getAdminToken(false);
        if (token == null || token.isBlank()) {
            return ApiResponse.fail("管理员账号 " + externalAuthController.adminLoginName()
                    + " 登录失败，请检查 EXTERNAL_RESCUE_ADMIN_LOGIN_NAME / EXTERNAL_RESCUE_ADMIN_PASSWORD");
        }
        return run(failLabel, token, Role.ADMIN, attempt);
    }

    private <T> ApiResponse<T> run(String failLabel, String token, Role role, Attempt<T> attempt) {
        try {
            return attempt.run(token);
        } catch (HttpStatusCodeException e) {
            if (e.getStatusCode().value() != 401) {
                log.error("{} HTTP 错误 status={}: {}", failLabel, e.getStatusCode(), e.getMessage());
                return ApiResponse.fail(failLabel + ": " + e.getMessage());
            }
            if (role == Role.OPERATOR && externalAuthController.usingManualToken()) {
                // 手动令牌没法自动刷新，再试一次还是同一个令牌，直接让人去换
                externalAuthController.markManualTokenRejected(token);
                log.warn("{} 401，手动填写的令牌被平台拒绝", failLabel);
                return ApiResponse.fail(failLabel + ": 平台拒绝了手动填写的 esb-token（401），可能已过期，请在顶栏「令牌」里重新填写");
            }
            log.warn("{} 401，刷新 token 后重试", failLabel);
            String fresh = switch (role) {
                case OPERATOR -> externalAuthController.getCachedToken(true);
                case CS -> externalAuthController.getCsToken(true);
                case ADMIN -> externalAuthController.getAdminToken(true);
            };
            if (fresh == null || fresh.isBlank()) {
                return ApiResponse.fail(role == Role.OPERATOR ? externalAuthController.operatorLoginFailure() : "刷新外部认证 token 失败");
            }
            try {
                return attempt.run(fresh);
            } catch (Exception ex) {
                log.error("{} 重试失败: {}", failLabel, ex.getMessage());
                return ApiResponse.fail(failLabel + ": " + ex.getMessage());
            }
        } catch (ResourceAccessException e) {
            log.error("{} 网络错误: {}", failLabel, e.getMessage());
            Throwable cause = e.getCause();
            return ApiResponse.fail(cause instanceof SocketTimeoutException
                    ? "外部服务连接超时，请检查服务器出站网络或配置 HTTP_PROXY_HOST/HTTP_PROXY_PORT"
                    : "外部服务不可达: " + e.getMessage());
        } catch (Exception e) {
            log.error("{} 失败: {}", failLabel, e.getMessage());
            return ApiResponse.fail(failLabel + ": " + e.getMessage());
        }
    }
}
