package com.bizagent.bootstrap.web;

import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 启动时告知浏览器应选择演示视图还是登录流程。 */
@RestController
@Profile({"demo & !local & !prod & !production", "local & !demo & !prod & !production"})
class AuthModeController {

    private final Environment environment;

    AuthModeController(Environment environment) {
        this.environment = environment;
    }

    @GetMapping("/api/auth/mode")
    Mode mode() {
        return new Mode(environment.acceptsProfiles(Profiles.of("local")) ? "local" : "demo");
    }

    /** @param mode 前端启动时使用的接入方式 */
    record Mode(String mode) {}
}
