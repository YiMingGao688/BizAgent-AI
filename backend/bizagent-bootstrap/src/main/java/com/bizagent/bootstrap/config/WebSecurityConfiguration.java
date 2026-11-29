package com.bizagent.bootstrap.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.web.SecurityFilterChain;

/** 演示环境只开放一个匿名只读入口，其余环境默认拒绝。 */
@Configuration(proxyBeanMethods = false)
@Profile("!local | demo | prod | production")
class WebSecurityConfiguration {

    @Bean
    SecurityFilterChain applicationSecurity(HttpSecurity http, Environment environment) throws Exception {
        boolean demo = environment.acceptsProfiles(Profiles.of("demo & !local & !prod & !production"));
        return http
                .authorizeHttpRequests(rules -> {
                    if (demo) {
                        rules.requestMatchers(HttpMethod.GET, "/api/dashboard", "/api/auth/mode", "/api/runtime").permitAll();
                    }
                    rules.anyRequest().denyAll();
                })
                .requestCache(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .exceptionHandling(errors -> errors.authenticationEntryPoint(
                        (request, response, failure) -> response.setStatus(401))
                        .accessDeniedHandler((request, response, failure) -> response.setStatus(403)))
                .build();
    }
}
