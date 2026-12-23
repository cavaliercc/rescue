package com.rescue.config;

import com.rescue.security.JwtAuthFilter;
import com.rescue.security.JwtUtil;
import com.rescue.service.UserService;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/** 用真实的安全配置，把代码里每一个接口都不带令牌请求一遍 */
class SecurityConfigTest {

    /** 不用登录的接口只有这些；要加新的，这里和 SecurityConfig 一起改 */
    private static final Set<String> OPEN =
            Set.of("POST /api/auth/login", "GET /api/health", "POST /api/callback/order");

    private static final UserService users = mock(UserService.class);

    private AnnotationConfigWebApplicationContext ctx;
    private MockMvc mvc;
    private String token;

    /** 接住所有请求：能走到这里就说明安全校验放行了 */
    @RestController
    static class Echo {
        @RequestMapping("/**")
        String any(HttpServletRequest r) {
            return "reached:" + (r.getUserPrincipal() == null ? "-" : r.getUserPrincipal().getName());
        }
    }

    @EnableWebMvc
    static class Beans {
        @Bean
        UserService userService() {
            return users;
        }
    }

    @BeforeEach
    void setUp() {
        reset(users);
        when(users.acceptsToken(eq("admin"), anyLong())).thenReturn(true);
        ctx = new AnnotationConfigWebApplicationContext();
        ctx.setServletContext(new MockServletContext());
        ctx.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", Map.of(
                "app.jwt.secret", "test-secret-test-secret-test-secret-test-secret", "app.jwt.expiration", "60000")));
        ctx.register(Beans.class, Echo.class, JwtUtil.class, JwtAuthFilter.class, SecurityConfig.class, CorsConfig.class);
        ctx.refresh();
        mvc = MockMvcBuilders.webAppContextSetup(ctx).addFilters(ctx.getBean("springSecurityFilterChain", Filter.class)).build();
        token = ctx.getBean(JwtUtil.class).generateToken("admin");
    }

    @AfterEach
    void close() {
        ctx.close();
    }

    private int status(String endpoint, String bearer) throws Exception {
        String[] p = endpoint.split(" ", 2);
        var req = request(HttpMethod.valueOf(p[0]), p[1]);
        if (bearer != null) req.header("Authorization", "Bearer " + bearer);
        return mvc.perform(req).andReturn().getResponse().getStatus();
    }

    /** 扫描 com.rescue 下所有 @RestController 的「方法 路径」，路径变量换成 1 */
    private static Set<String> endpoints() throws Exception {
        var scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        Set<String> out = new TreeSet<>();
        for (var def : scanner.findCandidateComponents("com.rescue")) {
            Class<?> type = Class.forName(def.getBeanClassName());
            if (type == Echo.class) continue;
            RequestMapping root = AnnotatedElementUtils.findMergedAnnotation(type, RequestMapping.class);
            String[] bases = root == null || root.path().length == 0 ? new String[]{""} : root.path();
            for (Method m : type.getDeclaredMethods()) {
                RequestMapping rm = AnnotatedElementUtils.findMergedAnnotation(m, RequestMapping.class);
                if (rm == null) continue;
                String[] paths = rm.path().length == 0 ? new String[]{""} : rm.path();
                for (String b : bases) for (String p : paths) for (var method : rm.method()) {
                    out.add(method.name() + " " + (b + p).replaceAll("\\{[^}]+}", "1"));
                }
            }
        }
        return out;
    }

    @Test
    void everyEndpointExceptTheListedOnesNeedsLogin() throws Exception {
        Set<String> all = endpoints();
        assertTrue(all.size() > 80, "接口没扫全：" + all.size());
        assertTrue(all.containsAll(OPEN), "放行名单里有不存在的接口");
        for (String e : all) {
            assertEquals(OPEN.contains(e) ? 200 : 401, status(e, null), e);
            assertEquals(200, status(e, token), e + "（已登录）");
        }
    }

    @Test
    void onlyTheExactMethodAndPathIsOpen() throws Exception {
        for (String e : new String[]{"GET /api/auth/login", "GET /api/callback/order", "POST /api/health",
                "GET /api/health/x", "GET /", "GET /api/nope", "GET /actuator/env"}) {
            assertEquals(401, status(e, null), e);
        }
    }

    @Test
    void badOrOrphanedTokensAreRefused() throws Exception {
        assertEquals(401, status("GET /api/task/status/all", "garbage"));
        assertEquals(401, status("GET /api/task/status/all", token.substring(0, token.length() - 4) + "AAAA"));
        String deleted = ctx.getBean(JwtUtil.class).generateToken("removed");
        assertEquals(401, status("GET /api/task/status/all", deleted), "账号删掉后旧令牌失效");
        assertEquals(200, status("POST /api/auth/login", "garbage"), "带着坏令牌也要能重新登录");
    }

    @Test
    void databaseTroubleIsNotReportedAsLoggedOut() throws Exception {
        when(users.acceptsToken(eq("admin"), anyLong())).thenThrow(new IllegalStateException("db down"));
        assertEquals(503, status("GET /api/task/status/all", token));
        assertEquals(200, status("GET /api/health", token));
        assertEquals(401, status("GET /api/task/status/all", null));
    }

    @Test
    void corsPreflightPassesWithoutToken() throws Exception {
        var res = mvc.perform(options("/api/task/start").header("Origin", "http://localhost:3000")
                .header("Access-Control-Request-Method", "POST")
                .header("Access-Control-Request-Headers", "authorization")).andReturn().getResponse();
        assertEquals(200, res.getStatus());
        assertEquals("http://localhost:3000", res.getHeader("Access-Control-Allow-Origin"));
    }
}
