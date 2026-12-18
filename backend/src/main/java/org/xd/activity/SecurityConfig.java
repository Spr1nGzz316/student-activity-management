package org.xd.activity;

import org.springframework.context.annotation.Bean;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
public class SecurityConfig {
    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    SecurityFilterChain security(HttpSecurity http, AdminService admins) throws Exception {
        Filter checkVersion = (request, response, chain) -> {
            var auth = SecurityContextHolder.getContext().getAuthentication();
            if (auth != null && auth.getPrincipal() instanceof AdminPrincipal user && !admins.isCurrent(user)) {
                new SecurityContextLogoutHandler().logout((HttpServletRequest) request,
                        (HttpServletResponse) response, auth);
                ((HttpServletResponse) response).setStatus(401);
                return;
            }
            chain.doFilter(request, response);
        };
        http.addFilterBefore(checkVersion, AuthorizationFilter.class);
        // 登录、退出由 Spring Security 处理。前端自行切换页面，无需重定向。
        http.authorizeHttpRequests(auth -> auth
                .requestMatchers("/api/auth/csrf", "/api/auth/login", "/error").permitAll()
                .requestMatchers(org.springframework.http.HttpMethod.GET,
                        "/api/public/activities/{code}", "/api/public/activities/{code}/attachments/{fileId}").permitAll()
                .requestMatchers(org.springframework.http.HttpMethod.POST,
                        "/api/public/activities/{code}/registrations",
                        "/api/public/activities/{code}/checkin/scan",
                        "/api/public/activities/{code}/checkin").permitAll()
                .anyRequest().hasRole("ADMIN"))
            .requestCache(cache -> cache.disable())
            .exceptionHandling(errors -> errors
                .authenticationEntryPoint((req, res, ex) -> res.setStatus(401)))
            .formLogin(login -> login
                .loginProcessingUrl("/api/auth/login")
                .successHandler((req, res, auth) -> res.setStatus(204))
                .failureHandler((req, res, ex) -> res.setStatus(401)))
            .logout(logout -> logout.logoutUrl("/api/auth/logout")
                .deleteCookies("ACTIVITY_SESSION")
                .logoutSuccessHandler((req, res, auth) -> res.setStatus(204)));
        return http.build();
    }
}
