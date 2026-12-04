package com.bizagent.iam.security;

import com.bizagent.iam.service.IamAccessService;
import jakarta.servlet.http.HttpServletResponse;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.security.web.header.HeaderWriterFilter;
import org.springframework.web.util.HttpSessionMutexListener;

/** 将认证交给 Spring Security，授权和会话复核使用 IAM 模块的 MySQL 数据。 */
@Configuration(proxyBeanMethods = false)
@Profile("local & !demo & !prod & !production")
@MapperScan("com.bizagent.iam.mapper")
class LocalSecurityConfiguration {

    @Bean
    PasswordEncoder iamPasswordEncoder() {
        return new BCryptPasswordEncoder();
    }

    /** 给同一次服务端会话的选店、登录、注销和流交付共用稳定的互斥对象。 */
    @Bean
    HttpSessionMutexListener iamSessionMutex() {
        return new HttpSessionMutexListener();
    }

    @Bean
    SecurityFilterChain iamSecurity(HttpSecurity http, DatabaseUserDetailsService details, PasswordEncoder encoder,
                                    IamAccessService access) throws Exception {
        var provider = new DaoAuthenticationProvider(details);
        provider.setPasswordEncoder(encoder);
        return http
                .authenticationProvider(provider)
                .csrf(csrf -> csrf.csrfTokenRepository(new HttpSessionCsrfTokenRepository()))
                .sessionManagement(session -> session.sessionFixation(fixation -> fixation.changeSessionId()))
                .requestCache(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(rules -> rules
                        .requestMatchers(HttpMethod.GET, "/api/auth/mode", "/api/auth/csrf", "/api/runtime").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/auth/login").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/auth/me", "/api/auth/shops", "/api/dashboard").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/business/categories", "/api/business/products",
                                "/api/business/products/*", "/api/business/orders", "/api/business/orders/*",
                                "/api/business/inventory", "/api/business/inventory/*").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/agent/status", "/api/agent/model-options", "/api/agent/conversations",
                                "/api/agent/conversations/*/messages", "/api/agent/tasks/*",
                                "/api/agent/conversations/*/tasks/*/presentation/*",
                                "/api/agent/tasks/*/events").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/agent/ask", "/api/agent/conversations",
                                "/api/agent/conversations/*/tasks", "/api/agent/tasks/*/cancel").authenticated()
                        .requestMatchers(HttpMethod.PATCH, "/api/agent/conversations/*").authenticated()
                        .requestMatchers(HttpMethod.DELETE, "/api/agent/conversations/*").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/governance/overview", "/api/governance/traces/*").authenticated()
                        .requestMatchers(HttpMethod.PUT, "/api/governance/policy").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/iam/accounts").authenticated()
                        .requestMatchers(HttpMethod.PUT, "/api/iam/accounts/*").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/knowledge/libraries", "/api/knowledge/libraries/*/documents",
                                "/api/knowledge/documents/*", "/api/knowledge/versions/*/file").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/knowledge/libraries", "/api/knowledge/libraries/*/documents",
                                "/api/knowledge/documents/*/versions", "/api/knowledge/documents/*/versions/*/retry",
                                "/api/knowledge/search", "/api/knowledge/search/debug",
                                "/api/knowledge/libraries/*/keyword-index").authenticated()
                        .requestMatchers(HttpMethod.PATCH, "/api/knowledge/libraries/*").authenticated()
                        .requestMatchers(HttpMethod.DELETE, "/api/knowledge/documents/*").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/execution/replenishments", "/api/execution/replenishments/*").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/execution/replenishments/previews",
                                "/api/execution/replenishments/*/submit", "/api/execution/replenishments/*/decision",
                                "/api/execution/replenishments/*/recover").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/auth/scope", "/api/auth/logout").authenticated()
                        .anyRequest().denyAll())
                .formLogin(login -> login.loginPage("/api/auth/login").loginProcessingUrl("/api/auth/login")
                        .successHandler((request, response, authentication) -> response.setStatus(HttpServletResponse.SC_NO_CONTENT))
                        .failureHandler((request, response, failure) -> response.setStatus(HttpServletResponse.SC_UNAUTHORIZED)))
                .logout(logout -> logout.logoutUrl("/api/auth/logout")
                        .deleteCookies("JSESSIONID")
                        .logoutSuccessHandler((request, response, authentication) -> response.setStatus(HttpServletResponse.SC_NO_CONTENT)))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, failure) -> response.setStatus(HttpServletResponse.SC_UNAUTHORIZED))
                        .accessDeniedHandler((request, response, failure) -> response.setStatus(HttpServletResponse.SC_FORBIDDEN)))
                .addFilterAfter(new SessionAccessFilter(access), HeaderWriterFilter.class)
                .build();
    }
}
