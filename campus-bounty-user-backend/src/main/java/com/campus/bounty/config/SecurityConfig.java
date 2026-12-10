package com.campus.bounty.config;

import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
@RequiredArgsConstructor
public class SecurityConfig {
    private final JwtAuthFilter jwtAuthFilter;

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http.csrf(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, exception) -> {
                            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                            response.setContentType("application/json;charset=UTF-8");
                            response.getWriter().write("{\"code\":40100,\"message\":\"未登录或登录已失效\",\"data\":null}");
                        })
                        // 已认证但无所需角色时返回 403，而不是被当作未登录返回 401。
                        .accessDeniedHandler((request, response, exception) -> {
                            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                            response.setContentType("application/json;charset=UTF-8");
                            response.getWriter().write("{\"code\":40300,\"message\":\"需要管理员权限\",\"data\":null}");
                        }))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, "/api/public/bounty-titles").permitAll()
                        .requestMatchers("/api/auth/**", "/uploads/**", "/ws/**").permitAll()
                        // 评审员：仪表盘只读
                        .requestMatchers(HttpMethod.GET, "/api/admin/dashboard")
                        .hasAnyRole("ADMIN", "REVIEWER")
                        // 案件详情页的凭证校验走订单路径，单独放行
                        .requestMatchers(HttpMethod.POST, "/api/admin/orders/*/delivery/verify")
                        .hasAnyRole("ADMIN", "REVIEWER")
                        // 揭示真实身份仅超管，必须放在 cases/** 之前
                        .requestMatchers(HttpMethod.POST, "/api/admin/cases/*/reveal-identity")
                        .hasRole("ADMIN")
                        // 争议全流程
                        .requestMatchers("/api/admin/cases", "/api/admin/cases/**")
                        .hasAnyRole("ADMIN", "REVIEWER")
                        .requestMatchers("/api/admin/verdicts/**",
                                "/api/admin/verdict-appeals", "/api/admin/verdict-appeals/**")
                        .hasAnyRole("ADMIN", "REVIEWER")
                        .requestMatchers("/api/admin/penalties", "/api/admin/penalties/**")
                        .hasAnyRole("ADMIN", "REVIEWER")
                        // 规则库只读；PUT 落到下面的 ADMIN-only
                        .requestMatchers(HttpMethod.GET, "/api/admin/rules", "/api/admin/rules/**")
                        .hasAnyRole("ADMIN", "REVIEWER")
                        // 其余管理端接口仅超管
                        .requestMatchers("/api/admin/**").hasRole("ADMIN")
                        .anyRequest().authenticated())
                .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }
}
