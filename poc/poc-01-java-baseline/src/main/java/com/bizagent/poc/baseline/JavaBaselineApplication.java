package com.bizagent.poc.baseline;

import java.util.regex.Pattern;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.core.env.Environment;

/** POC-01 启动入口，限定运行时连接隔离测试库。 */
@SpringBootApplication
public class JavaBaselineApplication {

    private static final Pattern POC_JDBC_URL = Pattern.compile(
            "jdbc:mysql://127\\.0\\.0\\.1:[1-9][0-9]{3,4}/bizagent_poc_[0-9a-f]{12}"
                    + "\\?sslMode=DISABLED&allowPublicKeyRetrieval=true");

    public static void main(String[] args) {
        SpringApplication application = new SpringApplication(JavaBaselineApplication.class);
        application.addInitializers(context -> requireIsolatedDatabase(context.getEnvironment()));
        application.run(args);
    }

    /** 在连接池与迁移初始化前拒绝正式库地址或独立迁移连接。 */
    private static void requireIsolatedDatabase(Environment environment) {
        String jdbcUrl = environment.getProperty("spring.datasource.url", "");
        String hikariUrl = environment.getProperty("spring.datasource.hikari.jdbc-url", jdbcUrl);
        if (!POC_JDBC_URL.matcher(jdbcUrl).matches()
                || !jdbcUrl.equals(hikariUrl)
                || !"bizagent_poc".equals(environment.getProperty("spring.datasource.username"))
                || environment.containsProperty("spring.flyway.url")
                || !"127.0.0.1".equals(environment.getProperty("server.address"))) {
            throw new IllegalStateException("POC-01 requires its dedicated loopback database and HTTP listener");
        }
    }
}
