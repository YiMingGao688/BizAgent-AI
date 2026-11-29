-- 知识引用与领域政策独立复核。政策状态可以在原件或向量服务中断时从 MySQL 读取。
CREATE TABLE biz_replenishment_policy (
    tenant_id BIGINT NOT NULL COMMENT '规则适用租户',
    version_code VARCHAR(64) NOT NULL COMMENT '当前领域规则版本',
    enabled BOOLEAN NOT NULL COMMENT '领域规则是否生效',
    expires_at TIMESTAMP(6) NULL COMMENT '规则到期时间，空表示长期有效',
    PRIMARY KEY (tenant_id),
    CONSTRAINT fk_replenishment_policy_tenant FOREIGN KEY (tenant_id) REFERENCES sys_tenant (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE exec_replenishment_draft (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '预览及草案唯一编号',
    tenant_id BIGINT NOT NULL COMMENT '草案归属租户',
    shop_id BIGINT NOT NULL COMMENT '草案归属店铺',
    owner_id BIGINT NOT NULL COMMENT '发起人',
    analysis_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '原分析任务编号',
    sku_id BIGINT NOT NULL COMMENT '店铺内冻结的 SKU',
    frozen JSON NOT NULL COMMENT '冻结业务条件和授权知识引用',
    state VARCHAR(24) NOT NULL COMMENT '预览、审批、执行或恢复状态',
    revision INT NOT NULL DEFAULT 1 COMMENT '状态版本，仅服务端递增',
    approved_by BIGINT NULL COMMENT '产生正式批准的独立用户',
    approved_version INT NULL COMMENT '用于执行与查单的唯一批准版本',
    attempts TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '执行领取次数，含一次授权重试',
    attempt_token CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '当次执行写入栅栏',
    expires_at TIMESTAMP(6) NULL COMMENT '提交后 24 小时到期',
    reason VARCHAR(320) NULL COMMENT '拒绝或恢复的公开原因',
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '预览生成时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_replenishment_analysis (tenant_id, shop_id, owner_id, analysis_id),
    UNIQUE KEY uk_replenishment_owner (tenant_id, owner_id, id),
    KEY ix_replenishment_draft_scope (tenant_id, shop_id, state, created_at),
    CONSTRAINT fk_replenishment_draft_sku FOREIGN KEY (tenant_id, shop_id, sku_id) REFERENCES biz_sku (tenant_id, shop_id, id),
    CONSTRAINT fk_replenishment_draft_owner FOREIGN KEY (owner_id) REFERENCES sys_user (id),
    CONSTRAINT fk_replenishment_draft_approver FOREIGN KEY (approved_by) REFERENCES sys_user (id),
    CONSTRAINT ck_replenishment_state CHECK (state IN ('PREVIEW','PENDING','APPROVED','EXECUTING','EXECUTED',
        'REJECTED','INVALIDATED','RETRYABLE','VERIFYING')),
    CONSTRAINT ck_replenishment_separation CHECK (approved_by IS NULL OR approved_by <> owner_id),
    CONSTRAINT ck_replenishment_attempts CHECK (attempts <= 2)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE exec_replenishment_submission (
    tenant_id BIGINT NOT NULL COMMENT '独立提交请求空间',
    owner_id BIGINT NOT NULL COMMENT '提交请求发起人',
    client_key CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '重放幂等标识',
    draft_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '永久绑定的预览版本',
    confirmed BOOLEAN NULL COMMENT '仅首次确认记录生效，其余键仅作为重放别名',
    PRIMARY KEY (tenant_id, owner_id, client_key),
    UNIQUE KEY uk_replenishment_confirmation (draft_id, confirmed),
    CONSTRAINT ck_replenishment_confirmation CHECK (confirmed IS NULL OR confirmed = TRUE),
    CONSTRAINT fk_replenishment_submission_draft FOREIGN KEY (tenant_id, owner_id, draft_id)
        REFERENCES exec_replenishment_draft (tenant_id, owner_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE exec_replenishment_audit (
    id BIGINT NOT NULL AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL COMMENT '操作人当前租户',
    shop_id BIGINT NOT NULL COMMENT '操作人当前店铺',
    draft_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '被操作的草案标识',
    actor_id BIGINT NOT NULL COMMENT '当前身份或原批准人',
    action_code VARCHAR(24) NOT NULL COMMENT '操作、结果或拒绝代码',
    note VARCHAR(320) NULL COMMENT '可追踪原因，无凭据与原始模型文本',
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    KEY ix_replenishment_audit (tenant_id, shop_id, draft_id, id),
    CONSTRAINT fk_replenishment_audit_scope FOREIGN KEY (tenant_id, shop_id) REFERENCES biz_shop (tenant_id, id),
    CONSTRAINT fk_replenishment_audit_actor FOREIGN KEY (actor_id) REFERENCES sys_user (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 建单是唯一业务写入。P0 的模拟单均待到货，库存台账不随建单改变。
CREATE TABLE biz_replenishment_order (
    order_no CHAR(40) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '模拟单号',
    tenant_id BIGINT NOT NULL COMMENT '所属租户',
    shop_id BIGINT NOT NULL COMMENT '所属店铺',
    sku_id BIGINT NOT NULL COMMENT '当前范围 SKU',
    draft_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '原草案标识',
    approved_version INT NOT NULL COMMENT '原批准版本',
    quantity BIGINT NOT NULL COMMENT '批准的补货件数',
    status VARCHAR(24) NOT NULL DEFAULT 'PENDING_RECEIPT' COMMENT '待到货',
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (order_no),
    UNIQUE KEY uk_replenishment_approved (tenant_id, draft_id, approved_version),
    UNIQUE KEY uk_replenishment_pending_sku (tenant_id, shop_id, sku_id),
    CONSTRAINT fk_replenishment_order_sku FOREIGN KEY (tenant_id, shop_id, sku_id) REFERENCES biz_sku (tenant_id, shop_id, id),
    CONSTRAINT ck_replenishment_quantity CHECK (quantity > 0),
    CONSTRAINT ck_replenishment_order_status CHECK (status = 'PENDING_RECEIPT')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT INTO sys_permission (code, name) VALUES
    ('replenishment:read', '读取获准模拟补货草案及回执'),
    ('replenishment:submit', '确认提交本人的模拟补货草案'),
    ('replenishment:approve', '在授权店铺审批他人的模拟补货草案及处理恢复');
