package com.rescue.controller;

import com.rescue.dto.ApiResponse;
import com.rescue.dto.ChangePasswordRequest;
import com.rescue.dto.LoginRequest;
import com.rescue.dto.LoginResponse;
import com.rescue.entity.User;
import com.rescue.security.JwtUtil;
import com.rescue.security.LoginAttempts;
import com.rescue.service.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.InternalAuthenticationServiceException;

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class AuthControllerTest {

    private final AuthenticationManager manager = mock(AuthenticationManager.class);
    private final JwtUtil jwt = mock(JwtUtil.class);
    private final UserService users = mock(UserService.class);
    private final PasswordEncoder encoder = new BCryptPasswordEncoder(4);
    private final AuthController controller = new AuthController(manager, jwt, users, new LoginAttempts(), encoder);

    @BeforeEach
    void setUp() {
        User u = new User();
        u.setUsername("admin");
        u.setPassword(encoder.encode("right"));
        when(users.findByUsername("admin")).thenReturn(u);
        when(jwt.generateToken("admin")).thenReturn("tok");
        when(manager.authenticate(any())).thenAnswer(inv -> {
            org.springframework.security.core.Authentication a = inv.getArgument(0);
            if ("down".equals(a.getCredentials())) throw new InternalAuthenticationServiceException("db down");
            if (!"right".equals(a.getCredentials())) throw new BadCredentialsException("bad");
            return a;
        });
    }

    private ApiResponse<LoginResponse> login(String password) {
        LoginRequest r = new LoginRequest();
        r.setUsername("admin");
        r.setPassword(password);
        MockHttpServletRequest http = new MockHttpServletRequest();
        http.setRemoteAddr("1.1.1.1");
        return controller.login(r, http);
    }

    @Test
    void warnsBeforeLockingThenRefusesEvenTheRightPassword() {
        assertEquals("用户名或密码错误", login("x").getMsg());
        assertEquals("用户名或密码错误", login("x").getMsg());
        assertEquals("用户名或密码错误，再错 2 次将锁定 5 分钟", login("x").getMsg());
        assertEquals("用户名或密码错误，再错 1 次将锁定 5 分钟", login("x").getMsg());
        ApiResponse<LoginResponse> fifth = login("x");
        assertEquals(429, fifth.getCode());
        assertEquals("连续输错 5 次，请 5 分钟后再试", fifth.getMsg());

        ApiResponse<LoginResponse> locked = login("right");
        assertEquals(429, locked.getCode());
        verify(manager, times(5)).authenticate(any());
    }

    @Test
    void successResetsTheCount() {
        for (int i = 0; i < 4; i++) login("x");
        assertEquals("tok", login("right").getData().getToken());
        assertEquals("用户名或密码错误", login("x").getMsg());
    }

    @Test
    void serverTroubleIsNotCounted() {
        for (int i = 0; i < 8; i++) {
            assertThrows(InternalAuthenticationServiceException.class, () -> login("down"));
        }
        assertEquals(200, login("right").getCode());
    }

    private ApiResponse<LoginResponse> change(String oldPassword, String newPassword) {
        ChangePasswordRequest r = new ChangePasswordRequest();
        r.setOldPassword(oldPassword);
        r.setNewPassword(newPassword);
        MockHttpServletRequest http = new MockHttpServletRequest();
        http.setRemoteAddr("1.1.1.1");
        return controller.changePassword(r, new UsernamePasswordAuthenticationToken("admin", null), http);
    }

    @Test
    void changesPasswordAndReturnsAFreshToken() {
        assertEquals("tok", change("right", "new-password").getData().getToken());
        verify(users).updatePassword(eq("admin"), argThat(h -> encoder.matches("new-password", h)));
    }

    @Test
    void refusesWeakOrRepeatedPasswordsWithoutCounting() {
        for (int i = 0; i < 6; i++) assertEquals("新密码至少 8 位", change("right", "short").getMsg());
        assertEquals("新密码不能和旧密码一样", change("same-one-1", "same-one-1").getMsg());
        assertTrue(change("right", "密".repeat(25)).getMsg().contains("太长"));
        assertEquals(200, change("right", "new-password").getCode());
    }

    @Test
    void guessingTheOldPasswordIsLimitedTogetherWithLogin() {
        for (int i = 0; i < 5; i++) assertEquals("当前密码不对", change("x", "new-password").getMsg());
        assertEquals(429, change("right", "new-password").getCode());
        assertEquals(429, login("right").getCode());
        verify(users, never()).updatePassword(any(), any());
    }
}
