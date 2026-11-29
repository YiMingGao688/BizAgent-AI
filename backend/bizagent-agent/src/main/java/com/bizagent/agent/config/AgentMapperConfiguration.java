package com.bizagent.agent.config;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/** 仅在已装配本机 MySQL 及会话鉴权的 profile 加载智能体持久化 Mapper。 */
@Configuration(proxyBeanMethods = false)
@Profile("local & !demo & !prod & !production")
@MapperScan("com.bizagent.agent.mapper")
class AgentMapperConfiguration {}
