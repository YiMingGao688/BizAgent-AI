-- 入库发布前保存已完成的批次，向量服务或额度恢复后只补未完成的批次。
CREATE TABLE kb_embedding_batch (
    version_id BIGINT NOT NULL COMMENT '所属的候选版本及入库任务',
    slice_offset INT NOT NULL COMMENT '该批第一条切片的零基偏移',
    vector_space VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '本批向量空间',
    input_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '有序批次文本的摘要',
    vector_payload JSON NOT NULL COMMENT '供应商已返回且经校验的有序向量，发布后清理',
    PRIMARY KEY (version_id, slice_offset),
    CONSTRAINT fk_kb_batch_task FOREIGN KEY (version_id) REFERENCES kb_ingest_task (version_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 旧版待核对状态继续暂停，管理员通过现有重试入口登记核对依据后方可重新受理。
CREATE TABLE kb_paid_retry_review (
    retry_trace_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '核对后新受理任务的追踪号',
    previous_trace_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '待核对任务原追踪号',
    version_id BIGINT NOT NULL COMMENT '原候选版本',
    reviewer_id BIGINT NOT NULL COMMENT '经 IAM 确认的核对管理员',
    provider_reference VARCHAR(80) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '账单或服务商工单引用编号',
    reviewed_at TIMESTAMP(3) NOT NULL COMMENT '人工核对生效时间',
    PRIMARY KEY (retry_trace_id),
    KEY ix_kb_paid_review_version (version_id, reviewed_at),
    CONSTRAINT fk_kb_paid_review_task FOREIGN KEY (version_id) REFERENCES kb_ingest_task (version_id),
    CONSTRAINT fk_kb_paid_review_user FOREIGN KEY (reviewer_id) REFERENCES sys_user (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
