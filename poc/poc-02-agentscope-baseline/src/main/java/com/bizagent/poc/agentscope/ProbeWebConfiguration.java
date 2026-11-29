package com.bizagent.poc.agentscope;

import java.security.Principal;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.bizagent.poc.agentscope.ProbeProtocol.Result;

/** 同源会话仅用于验证 MVC 读取受保护的结果，分析由实验入口发起。 */
@Configuration(proxyBeanMethods = false)
class ProbeWebConfiguration {

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    UserDetailsService fixtureLogins(FixtureDirectory directory, PasswordEncoder encoder,
                                     @Value("${poc.fixture-login:}") String fixturePassword) {
        var users = new InMemoryUserDetailsManager();
        if (!fixturePassword.isBlank()) {
            String passwordHash = encoder.encode(fixturePassword);
            directory.actors().forEach(actor -> users.createUser(User.withUsername(actor.userId())
                    .password(passwordHash).authorities("POC_READER").build()));
        }
        return users;
    }

    @Bean
    SecurityFilterChain sessionProtection(HttpSecurity http) throws Exception {
        return http.authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, "/api/csrf").permitAll()
                        .anyRequest().authenticated())
                .requestCache(cache -> cache.disable())
                .exceptionHandling(errors -> errors.authenticationEntryPoint(
                        (request, response, failure) -> response.setStatus(401)))
                .formLogin(login -> login.loginPage("/api/login").loginProcessingUrl("/api/login")
                        .successHandler((request, response, auth) -> response.setStatus(204))
                        .failureHandler((request, response, failure) -> response.setStatus(401)).permitAll())
                .build();
    }
}

/** 应用结果读取出口，按当前主体和授权检查运行归属。 */
@RestController
class ProbeResultController {

    private final ProbeRunner runner;
    private final FixtureDirectory directory;

    ProbeResultController(ProbeRunner runner, FixtureDirectory directory) {
        this.runner = runner;
        this.directory = directory;
    }

    /** 同源模拟客户端获取会话 CSRF 参数。 */
    @GetMapping("/api/csrf")
    CsrfView csrf(CsrfToken csrf) {
        return new CsrfView(csrf.getHeaderName(), csrf.getToken());
    }

    /** 仅运行所有者且授权有效时可读取已校验的应用结果。 */
    @GetMapping("/api/runs/{requestId}")
    Result result(Principal principal, @PathVariable String requestId) {
        ProbeRun run = runner.get(requestId);
        var viewer = directory.actors().stream()
                .filter(actor -> actor.userId().equals(principal.getName())).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN));
        if (run == null || !run.canObserve(viewer)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        if (run.result() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT);
        }
        return run.result();
    }

    /** @param headerName 同源请求提交头
     * @param token 凭证会话中的令牌，仅给当前客户端
     */
    record CsrfView(String headerName, String token) {
    }
}
