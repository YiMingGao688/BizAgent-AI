package com.bizagent.bootstrap.config;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

import java.util.regex.Pattern;

/** 本机访问回环库。Compose 仅允许同一私有网络中的指定 MySQL 服务和库名。 */
@Configuration(proxyBeanMethods = false)
@Profile("local & !demo & !prod & !production")
@EnableConfigurationProperties(DataSourceProperties.class)
class LocalDatabaseConfiguration {

    private static final Pattern LOCAL_DB = Pattern.compile(
            "^jdbc:mysql://(?:127\\.0\\.0\\.1|localhost|\\[::1\\])(?::[0-9]{1,5})?/bizagent_(?:local|iam_test|rag_eval|rag_regression|kb_mq_test|round12_test)(?:\\?.*)?$");
    private static final Pattern COMPOSE_DB = Pattern.compile("^jdbc:mysql://mysql:3306/bizagent_release(?:\\?.*)?$");

    @Bean
    @ConfigurationProperties("spring.datasource.hikari")
    HikariDataSource dataSource(DataSourceProperties properties, Environment environment) {
        boolean compose = environment.acceptsProfiles(Profiles.of("compose"));
        if (properties.getUrl() == null || !(compose ? COMPOSE_DB : LOCAL_DB).matcher(properties.getUrl()).matches()
                || properties.getUsername() == null || properties.getUsername().isBlank()
                || properties.getPassword() == null || properties.getPassword().isBlank()
                || compose && (!"bizagent_app".equals(properties.getUsername()) || properties.getPassword().length() < 32)) {
            throw new IllegalStateException("BizAgent data source is outside the configured deployment boundary");
        }
        return properties.initializeDataSourceBuilder().type(HikariDataSource.class).build();
    }
}
