package com.rescue.config;

import com.rescue.security.JwtAuthFilter;
import jakarta.servlet.DispatcherType;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
@EnableWebSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtAuthFilter jwtAuthFilter;
    private final UserDetailsService userDetailsService;

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        return http
                .csrf(AbstractHttpConfigurer::disable)
                // 用 CorsConfig 的 corsFilter：跨域预检（OPTIONS）不带令牌，要在登录校验之前处理
                .cors(Customizer.withDefaults())
                .authorizeHttpRequests(auth -> auth
                        // SseEmitter 结束时 Tomcat 会发起 ASYNC 分发；初始 REQUEST 已做 JWT 鉴权，STATELESS 下需放行 ASYNC/ERROR 分发
                        .dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll()
                        // 默认都要登录，不用登录的在这里逐个列出（SecurityConfigTest 会核对每一个接口）
                        .requestMatchers(HttpMethod.POST, "/api/auth/login").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/health").permitAll()
                        // 平台推送订单用，平台没有本系统的登录令牌；只写 rescue_case 表
                        .requestMatchers(HttpMethod.POST, "/api/callback/order").permitAll()
                        .anyRequest().authenticated())
                .exceptionHandling(e -> e.authenticationEntryPoint((req, resp, ex) -> {
                    // 查不了用户（数据库断了）不等于没登录：回 503，否则前端会把所有人踢回登录页
                    boolean unavailable = req.getAttribute(JwtAuthFilter.USER_LOOKUP_FAILED) != null;
                    resp.setStatus(unavailable ? 503 : 401);
                    resp.setContentType("application/json;charset=UTF-8");
                    resp.getWriter().write(unavailable
                            ? "{\"code\":503,\"msg\":\"服务暂时不可用，请稍后再试\"}"
                            : "{\"code\":401,\"msg\":\"未登录或登录已过期，请重新登录\"}");
                }))
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authenticationProvider(authenticationProvider())
                .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class)
                .build();
    }

    @Bean
    public AuthenticationProvider authenticationProvider() {
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider();
        provider.setUserDetailsService(userDetailsService);
        provider.setPasswordEncoder(passwordEncoder());
        return provider;
    }

    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration config) throws Exception {
        return config.getAuthenticationManager();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
