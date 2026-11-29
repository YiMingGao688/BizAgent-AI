-- 已发布版本、原件键和切片 ID 沿用现有结构。旧任务缺少可信提交人，仅允许管理员重新受理。
ALTER TABLE kb_ingest_task
    ADD COLUMN request_user_id BIGINT NULL COMMENT '受理时经 IAM 验证的提交人',
    ADD COLUMN request_shop_id BIGINT NULL COMMENT '受理店铺，租户从该版本所属文档推导',
    ADD COLUMN request_auth_version INT NULL COMMENT '受理账号版本，变化后原任务不能续跑',
    ADD COLUMN trace_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '一次人工受理及其自动重试共用的跟踪号',
    ADD COLUMN dispatch_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '本次生效的投递编号，旧编号不能领取',
    ADD COLUMN cycle_attempts INT NOT NULL DEFAULT 0 COMMENT '上次人工受理后自动领取的次数',
    ADD COLUMN run_token CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '本次领取的发布栅栏',
    ADD COLUMN lease_until TIMESTAMP(3) NULL COMMENT '消费租约截止时间',
    ADD COLUMN accepted_at TIMESTAMP(3) NULL COMMENT '任务或人工重试受理时刻',
    ADD COLUMN paid_hold BOOLEAN NOT NULL DEFAULT FALSE COMMENT '可能已发生付费调用，自动或普通人工重试暂停',
    ADD KEY ix_kb_ingest_lease (lease_until, version_id);

CREATE TABLE kb_ingest_outbox (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '消息唯一键，正文只携带此标识',
    version_id BIGINT NOT NULL COMMENT '入库任务版本',
    trace_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '生成事件时的人工受理追踪号',
    kind VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'INGEST 或 DEAD',
    state VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING' COMMENT '待发送、已发送或已确认持久化',
    available_at TIMESTAMP(3) NOT NULL COMMENT '下次允许发送时间，业务重试也使用此字段',
    send_attempts INT NOT NULL DEFAULT 0 COMMENT '中继实发次数',
    last_error VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '最近一次发送失败分类',
    sent_at TIMESTAMP(3) NULL COMMENT '最近一次被 Broker 接收的时间',
    replays INT NOT NULL DEFAULT 0 COMMENT '已发未领时重新激活的次数',
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY ix_kb_outbox_ready (state,available_at,id),
    KEY ix_kb_outbox_sent (state,sent_at,id),
    KEY ix_kb_outbox_version (version_id,id),
    CONSTRAINT fk_kb_outbox_task FOREIGN KEY (version_id) REFERENCES kb_ingest_task(version_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

UPDATE kb_version v JOIN kb_ingest_task t ON t.version_id=v.id
SET v.status='FAILED',t.stage='FAILED',t.error_code='INTERRUPTED'
WHERE v.status IN ('UPLOADING','PROCESSING');
