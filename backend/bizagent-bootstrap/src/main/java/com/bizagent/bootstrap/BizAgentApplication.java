package com.bizagent.bootstrap;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;

/** 组装已启用的 BizAgent 模块，正式账号由后续 IAM 显式提供。 */
@SpringBootApplication(scanBasePackages = "com.bizagent", exclude = {UserDetailsServiceAutoConfiguration.class, DataSourceAutoConfiguration.class})
public class BizAgentApplication {

    public static void main(String[] args) {
        SpringApplication.run(BizAgentApplication.class, args);
    }
}
