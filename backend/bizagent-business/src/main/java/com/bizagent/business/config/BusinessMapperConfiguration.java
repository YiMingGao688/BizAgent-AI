package com.bizagent.business.config;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/** 只在具备项目隔离数据源的 local 模式装配业务 Mapper。 */
@Configuration(proxyBeanMethods = false)
@Profile("local & !demo & !prod & !production")
@MapperScan("com.bizagent.business.mapper")
class BusinessMapperConfiguration {
}
