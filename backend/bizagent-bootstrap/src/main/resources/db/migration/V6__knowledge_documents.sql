-- P0 知识范围由租户和角色控制。若目录未开放，只有同租户知识管理员可见。
INSERT INTO sys_permission (code, name) VALUES
    ('knowledge:read', '检索和读取当前授权知识'),
    ('knowledge:manage', '管理本租户的知识库、文档和版本');

CREATE TABLE kb_library (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '知识库标识',
    tenant_id BIGINT NOT NULL COMMENT '可信租户',
    name VARCHAR(80) NOT NULL COMMENT '租户内知识库名称',
    admin_only BOOLEAN NOT NULL DEFAULT FALSE COMMENT '仅知识管理员可见',
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_kb_library_name (tenant_id, name),
    UNIQUE KEY uk_kb_library_tenant (tenant_id, id),
    CONSTRAINT fk_kb_library_tenant FOREIGN KEY (tenant_id) REFERENCES sys_tenant (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE kb_document (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '文档标识',
    tenant_id BIGINT NOT NULL COMMENT '可信租户',
    library_id BIGINT NOT NULL COMMENT '所属知识库',
    name VARCHAR(160) NOT NULL COMMENT '文档显示名',
    policy_code VARCHAR(40) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '显式登记且同租户唯一的模拟政策用途',
    active_version_id BIGINT NULL COMMENT '当前允许检索及打开原件的版本',
    deleted_at TIMESTAMP(3) NULL COMMENT '删除时立即取消有效版本',
    current_name VARCHAR(160) GENERATED ALWAYS AS (IF(deleted_at IS NULL, name, NULL)) STORED COMMENT '未删除文档的同库唯一名称',
    cleanup_pending BOOLEAN NOT NULL DEFAULT FALSE COMMENT '是否还有待清理的对象或索引',
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY ix_kb_document_library (tenant_id, library_id, deleted_at, id),
    UNIQUE KEY uk_kb_document_name (tenant_id, library_id, current_name),
    UNIQUE KEY uk_kb_document_policy (tenant_id, policy_code),
    CONSTRAINT fk_kb_document_library FOREIGN KEY (tenant_id, library_id) REFERENCES kb_library (tenant_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE kb_version (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '文档物理版本标识',
    document_id BIGINT NOT NULL COMMENT '所属文档',
    version_no INT NOT NULL COMMENT '文档内可展示版本号',
    object_key VARCHAR(160) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '私有原件对象路径',
    checksum CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '原件 SHA-256',
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'UPLOADING PROCESSING READY FAILED RETIRED',
    vector_space VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '成功写入的向量空间标识',
    page_count INT NULL COMMENT '原件物理页数',
    chunk_count INT NULL COMMENT '可定位的文本切片数',
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_kb_version_object (object_key),
    UNIQUE KEY uk_kb_version_num (document_id, version_no),
    UNIQUE KEY uk_kb_version_document (document_id, id),
    CONSTRAINT fk_kb_version_document FOREIGN KEY (document_id) REFERENCES kb_document (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

ALTER TABLE kb_document ADD CONSTRAINT fk_kb_document_active_version
    FOREIGN KEY (id, active_version_id) REFERENCES kb_version (document_id, id);

CREATE TABLE kb_chunk (
    id VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '版本与顺序生成的稳定索引主键',
    version_id BIGINT NOT NULL COMMENT '来源版本',
    page_no INT NOT NULL COMMENT '从 1 开始的 PDF 物理页',
    content TEXT NOT NULL COMMENT '同页文本切片',
    verified_policy BOOLEAN NOT NULL DEFAULT FALSE COMMENT '切片含已登记的规则标记且文档规则无歧义',
    PRIMARY KEY (id),
    KEY ix_kb_chunk_page (version_id, page_no, id),
    CONSTRAINT fk_kb_chunk_version FOREIGN KEY (version_id) REFERENCES kb_version (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE kb_ingest_task (
    version_id BIGINT NOT NULL COMMENT '一个版本仅有一项可重试的入库任务',
    stage VARCHAR(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '上传 解析 切片 向量化 索引或终态',
    attempts INT NOT NULL DEFAULT 0 COMMENT '领取的实际入库次数',
    error_code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NULL COMMENT '公开失败码并保留可重试状态',
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (version_id),
    CONSTRAINT fk_kb_ingest_version FOREIGN KEY (version_id) REFERENCES kb_version (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
