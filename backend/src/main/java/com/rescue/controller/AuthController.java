package com.rescue.controller;

import com.rescue.dto.ApiResponse;
import com.rescue.dto.ChangePasswordRequest;
import com.rescue.dto.LoginRequest;
import com.rescue.dto.LoginResponse;
import com.rescue.entity.User;
import com.rescue.security.JwtUtil;
import com.rescue.security.LoginAttempts;
import com.rescue.service.UserService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;

@Slf4j
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthenticationManager authenticationManager;
    private final JwtUtil jwtUtil;
    private final UserService userService;
    private final LoginAttempts loginAttempts;
    private final PasswordEncoder passwordEncoder;

    /** 失败也回 HTTP 200，看 body 里的 code：401 = 用户名或密码错误，429 = 输错太多次、暂时锁定 */
    @PostMapping("/login")
    public ApiResponse<LoginResponse> login(@Valid @RequestBody LoginRequest request, HttpServletRequest http) {
        String username = request.getUsername();
        // 真实客户端 IP：由 server.tomcat.remoteip 从 X-Forwarded-For 里还原
        String ip = http.getRemoteAddr();
        LoginAttempts.Ticket ticket = loginAttempts.tryAcquire(username, ip);
        if (ticket.blocked()) {
            return ApiResponse.fail(429, "输错次数太多，请 " + waitText(ticket.blockedSeconds()) + "后再试");
        }
        User user;
        try {
            authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(username, request.getPassword()));
            user = userService.findByUsername(username);
        } catch (BadCredentialsException e) {
            if (ticket.left() == 0) {
                log.warn("登录连续失败 {} 次，锁定 {} 分钟，ip={}",
                        LoginAttempts.MAX_FAILURES, LoginAttempts.LOCK.toMinutes(), ip);
                return ApiResponse.fail(429, "连续输错 " + LoginAttempts.MAX_FAILURES + " 次，请 "
                        + waitText(LoginAttempts.LOCK.toSeconds()) + "后再试");
            }
            return ApiResponse.fail(401, ticket.left() <= 2
                    ? "用户名或密码错误，再错 " + ticket.left() + " 次将锁定 " + LoginAttempts.LOCK.toMinutes() + " 分钟"
                    : "用户名或密码错误");
        } catch (RuntimeException e) {
            loginAttempts.release(username, ip);
            throw e;
        }
        loginAttempts.succeeded(username, ip);

        String token = jwtUtil.generateToken(user.getUsername());
        return ApiResponse.ok(new LoginResponse(token, user.getUsername()));
    }

    /**
     * 改自己的密码。成功后之前签发的令牌全部作废（别的设备要重新登录），返回新令牌让当前页面继续用。
     * 旧密码输错和登录共用一套次数限制。
     */
    @PostMapping("/password")
    public ApiResponse<LoginResponse> changePassword(@RequestBody ChangePasswordRequest request,
                                                     Authentication current, HttpServletRequest http) {
        String username = current.getName();
        String oldPassword = request.getOldPassword() == null ? "" : request.getOldPassword();
        String newPassword = request.getNewPassword() == null ? "" : request.getNewPassword();
        if (newPassword.length() < 8) return ApiResponse.fail(400, "新密码至少 8 位");
        // BCrypt 只看前 72 字节，再长的部分不起作用
        if (newPassword.getBytes(StandardCharsets.UTF_8).length > 72) return ApiResponse.fail(400, "新密码太长（最多 72 字节）");
        if (newPassword.equals(oldPassword)) return ApiResponse.fail(400, "新密码不能和旧密码一样");

        String ip = http.getRemoteAddr();
        LoginAttempts.Ticket ticket = loginAttempts.tryAcquire(username, ip);
        if (ticket.blocked()) {
            return ApiResponse.fail(429, "输错次数太多，请 " + waitText(ticket.blockedSeconds()) + "后再试");
        }
        User user = userService.findByUsername(username);
        if (!passwordEncoder.matches(oldPassword, user.getPassword())) {
            return ApiResponse.fail(400, "当前密码不对");
        }
        loginAttempts.succeeded(username, ip);
        userService.updatePassword(username, passwordEncoder.encode(newPassword));
        log.info("{} 修改了登录密码", username);
        return ApiResponse.ok(new LoginResponse(jwtUtil.generateToken(username), username));
    }

    private static String waitText(long seconds) {
        return seconds < 60 ? seconds + " 秒" : (seconds + 59) / 60 + " 分钟";
    }
}
