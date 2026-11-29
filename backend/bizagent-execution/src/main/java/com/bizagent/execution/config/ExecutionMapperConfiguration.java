package com.bizagent.execution.config;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/** 模拟环境显式配置审批和审计持久层。 */
@Configuration(proxyBeanMethods = false)
@Profile("local & !demo & !prod & !production")
@MapperScan("com.bizagent.execution.mapper")
class ExecutionMapperConfiguration {}
