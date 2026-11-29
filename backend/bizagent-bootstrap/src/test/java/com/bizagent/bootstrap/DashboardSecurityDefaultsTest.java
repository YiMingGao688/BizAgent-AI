package com.bizagent.bootstrap;

import com.bizagent.business.service.DashboardDemoService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
class DashboardSecurityDefaultsTest {

    @Autowired
    ApplicationContext context;

    @Test
    void defaultProfileDoesNotInstantiateDemoBusinessService() {
        assertTrue(context.getBeansOfType(DashboardDemoService.class).isEmpty());
        assertTrue(context.getBeansOfType(org.springframework.security.web.SecurityFilterChain.class).size() == 1);
    }

    @Test
    void prodProfilePreventsDemoFromBeingActivated() {
        try (var app = new SpringApplicationBuilder(BizAgentApplication.class)
                .profiles("demo", "prod")
                .properties("server.port=0", "spring.main.banner-mode=off")
                .run()) {
            assertTrue(app.getBeansOfType(DashboardDemoService.class).isEmpty());
        }
    }
}
