-- 模型治理单独持久化脱敏元数据。业务单据、批准流程和已发布知识索引保持原表。
INSERT INTO sys_permission (code,name) VALUES
    ('governance:manage','管理租户模型策略和查看授权店铺追踪'),
    ('governance:select','在当前店铺经营分析中手动选择获准模型');

ALTER TABLE agent_task ADD COLUMN requested_model VARCHAR(40) NULL COMMENT '受理时已核准的模型目录键';

CREATE TABLE ai_route_policy (
    tenant_id BIGINT NOT NULL COMMENT '可信租户',
    mode VARCHAR(12) NOT NULL COMMENT 'FIXED、AUTO 或 MANUAL',
    model_key VARCHAR(40) NOT NULL COMMENT '服务端模型目录键',
    PRIMARY KEY (tenant_id),
    CONSTRAINT fk_route_policy_tenant FOREIGN KEY (tenant_id) REFERENCES sys_tenant(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE ai_budget_guard (
    tenant_id BIGINT NOT NULL COMMENT '串行化该租户的预算预占',
    PRIMARY KEY (tenant_id),
    CONSTRAINT fk_budget_tenant FOREIGN KEY (tenant_id) REFERENCES sys_tenant(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE ai_trace (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '应用生成的追踪标识，对话任务复用任务 ID',
    session_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '业务会话标识，不含认证 Cookie',
    tenant_id BIGINT NOT NULL COMMENT '可信租户',
    shop_id BIGINT NOT NULL COMMENT '当前授权店铺',
    origin VARCHAR(24) NOT NULL COMMENT 'CHAT、RAG 或 INGEST',
    state VARCHAR(24) NOT NULL DEFAULT 'RUNNING' COMMENT '实际应用终态',
    started_at TIMESTAMP(6) NOT NULL COMMENT '受理时刻，UTC',
    elapsed_ms BIGINT NULL COMMENT '终态耗时',
    PRIMARY KEY (id),
    KEY ix_trace_scope (tenant_id,shop_id,started_at,id),
    CONSTRAINT fk_trace_shop FOREIGN KEY (tenant_id,shop_id) REFERENCES biz_shop(tenant_id,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE ai_trace_stage (
    id BIGINT NOT NULL AUTO_INCREMENT,
    trace_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '所属应用追踪',
    stage VARCHAR(32) NOT NULL COMMENT '固定阶段代码',
    label VARCHAR(85) NULL COMMENT '服务端固定工具、策略或关联草案编号',
    started_at TIMESTAMP(6) NOT NULL COMMENT '阶段开始时刻，UTC',
    elapsed_ms BIGINT NOT NULL COMMENT '阶段耗时',
    state VARCHAR(24) NOT NULL COMMENT '阶段结果',
    reason VARCHAR(100) NULL COMMENT '公开的原因码',
    detail JSON NULL COMMENT '脱敏路由决策，包含候选目录键',
    PRIMARY KEY(id),
    KEY ix_stage_trace (trace_id,started_at,id),
    CONSTRAINT fk_stage_trace FOREIGN KEY (trace_id) REFERENCES ai_trace(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE ai_model_usage (
    id BIGINT NOT NULL AUTO_INCREMENT,
    trace_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '所属应用追踪',
    session_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '计量使用的业务会话',
    tenant_id BIGINT NOT NULL COMMENT '预算所属租户',
    kind VARCHAR(20) NOT NULL COMMENT 'CHAT、EMBEDDING、REWRITE 或 RERANK',
    provider_code VARCHAR(24) NOT NULL COMMENT '受信任的提供方代码',
    model_id VARCHAR(80) NOT NULL COMMENT '实际调用模型',
    simulated BOOLEAN NOT NULL COMMENT '用量是否来自本机可控模型',
    input_tokens INT NULL COMMENT '供应商实际输入，缺失为空',
    output_tokens INT NULL COMMENT '供应商实际输出，缺失为空',
    cached_tokens INT NULL COMMENT '供应商明确报告的缓存输入',
    charge_tokens BIGINT NOT NULL COMMENT '预算占用，未决或未知时保留保守预占',
    charge_cost DECIMAL(21,10) NOT NULL COMMENT '预算使用的保守金额',
    estimated_cost DECIMAL(21,10) NULL COMMENT '按真实已知用量计算的估算费用',
    currency VARCHAR(3) NOT NULL COMMENT '单价币种，禁止跨币种求和',
    price_version VARCHAR(48) NOT NULL COMMENT '本次请求使用的计价版本',
    started_at TIMESTAMP(6) NOT NULL COMMENT '模型请求开始时刻，UTC',
    usage_day DATE NOT NULL COMMENT '租户按北京时间预算日',
    elapsed_ms BIGINT NULL COMMENT '完成、失败或取消时长',
    status VARCHAR(24) NOT NULL COMMENT '调用状态或未决预占',
    reason VARCHAR(100) NULL COMMENT '异常分类',
    PRIMARY KEY (id),
    KEY ix_usage_task (trace_id,id),
    KEY ix_usage_session (tenant_id,session_id),
    KEY ix_usage_day (tenant_id,usage_day),
    CONSTRAINT fk_usage_trace FOREIGN KEY (trace_id) REFERENCES ai_trace(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
