package com.bizagent.poc.agentscope;

import java.nio.file.Path;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

/** POC-02 的单一 Spring Boot 启动入口，默认不接外部模型。 */
@SpringBootApplication
public class AgentScopeBaselineApplication {

    public static void main(String[] args) {
        SpringApplication.run(AgentScopeBaselineApplication.class, args);
    }

    @Bean
    FixtureDirectory fixtureDirectory() {
        return new FixtureDirectory();
    }

    @Bean
    ProbeRunner probeRunner(FixtureDirectory directory,
                           @Value("${poc.workspace-root:target/harness-workspaces}") String workspaces) {
        return new ProbeRunner(directory, Path.of(workspaces), ProbeRunner.DEFAULT_DEADLINE);
    }
}
