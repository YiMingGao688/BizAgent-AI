package com.bizagent.knowledge.config;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/** 只由使用项目 MySQL 和可信 IAM 的本机配置装配知识 Mapper。 */
@Configuration(proxyBeanMethods = false)
@Profile("local & !demo & !prod & !production")
@MapperScan("com.bizagent.knowledge.mapper")
class KnowledgeMapperConfiguration {}
