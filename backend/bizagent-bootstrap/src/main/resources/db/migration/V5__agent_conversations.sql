-- 经营助手的会话、发送记录与可恢复状态。同一会话的提交由服务端锁定会话行。
CREATE TABLE agent_conversation (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '会话 UUID',
    user_id BIGINT NOT NULL COMMENT '唯一可访问的登录主体',
    tenant_id BIGINT NOT NULL COMMENT '会话创建时的可信租户',
    shop_id BIGINT NOT NULL COMMENT '会话创建时的可信店铺',
    title VARCHAR(80) NOT NULL COMMENT '用户可修改的会话名称',
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '最近一次编辑或交互时间',
    PRIMARY KEY (id),
    KEY ix_agent_conversation_scope (user_id, tenant_id, shop_id, updated_at DESC, id),
    CONSTRAINT fk_agent_conversation_user FOREIGN KEY (user_id) REFERENCES sys_user (id),
    CONSTRAINT fk_agent_conversation_shop FOREIGN KEY (tenant_id, shop_id) REFERENCES biz_shop (tenant_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE agent_task (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '一次受理的分析任务 UUID',
    conversation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '所属会话',
    client_request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '会话内幂等提交标识',
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '受理、执行或终态',
    model_mode VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '实际选择的模型模式',
    model_name VARCHAR(80) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '选用的模型标识',
    inventory_scope BOOLEAN NOT NULL COMMENT '创建时工具集是否包含库存权限',
    tool_steps JSON NOT NULL COMMENT '有序的工具名称和执行阶段，无模型原文和业务数值',
    error_code VARCHAR(40) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '公开失败类型',
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '任务受理时间',
    started_at TIMESTAMP(6) NULL COMMENT '实际开始时间',
    finished_at TIMESTAMP(6) NULL COMMENT '终态提交时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_agent_task_submission (conversation_id, client_request_id),
    KEY ix_agent_task_history (conversation_id, created_at DESC, id),
    CONSTRAINT fk_agent_task_conversation FOREIGN KEY (conversation_id) REFERENCES agent_conversation (id)
        ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE agent_message (
    task_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '同轮用户消息与助手结果的任务标识',
    role VARCHAR(12) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'USER 或 ASSISTANT',
    body MEDIUMTEXT NOT NULL COMMENT '用户文本或应用验证后的结构化结果 JSON',
    PRIMARY KEY (task_id, role),
    CONSTRAINT fk_agent_message_task FOREIGN KEY (task_id) REFERENCES agent_task (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
