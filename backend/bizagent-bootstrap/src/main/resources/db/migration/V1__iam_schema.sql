-- 全局账号、租户 RBAC 和显式店铺授权。复合外键约束绑定的租户一致。
CREATE TABLE sys_tenant (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '租户主键',
    code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '全局租户编码',
    name VARCHAR(100) NOT NULL COMMENT '租户显示名',
    enabled BOOLEAN NOT NULL DEFAULT TRUE COMMENT '是否开放访问',
    PRIMARY KEY (id),
    UNIQUE KEY uk_tenant_code (code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE sys_user (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '全局登录主体',
    username VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '规范化登录名',
    display_name VARCHAR(100) NOT NULL COMMENT '用户显示名',
    password_hash CHAR(60) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT 'BCrypt 散列',
    enabled BOOLEAN NOT NULL DEFAULT TRUE COMMENT '是否可以登录和访问',
    auth_version INT NOT NULL DEFAULT 0 COMMENT '密码或状态改变时同步递增',
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_user_username (username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE sys_role (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '角色主键',
    tenant_id BIGINT NOT NULL COMMENT '所属租户',
    code VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '租户内角色编码',
    name VARCHAR(100) NOT NULL COMMENT '角色显示名',
    PRIMARY KEY (id),
    UNIQUE KEY uk_role_tenant_code (tenant_id, code),
    UNIQUE KEY uk_role_tenant_id (tenant_id, id),
    CONSTRAINT fk_role_tenant FOREIGN KEY (tenant_id) REFERENCES sys_tenant (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE sys_permission (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '权限主键',
    code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '鉴权使用的权限码',
    name VARCHAR(100) NOT NULL COMMENT '权限说明',
    PRIMARY KEY (id),
    UNIQUE KEY uk_permission_code (code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE sys_user_role (
    user_id BIGINT NOT NULL COMMENT '登录主体',
    tenant_id BIGINT NOT NULL COMMENT '绑定所属租户，也是租户成员依据',
    role_id BIGINT NOT NULL COMMENT '同一租户内的角色',
    PRIMARY KEY (user_id, tenant_id, role_id),
    KEY ix_user_role_tenant_role (tenant_id, role_id),
    CONSTRAINT fk_user_role_user FOREIGN KEY (user_id) REFERENCES sys_user (id),
    CONSTRAINT fk_user_role_role FOREIGN KEY (tenant_id, role_id) REFERENCES sys_role (tenant_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE sys_role_permission (
    role_id BIGINT NOT NULL COMMENT '获准的租户角色',
    permission_id BIGINT NOT NULL COMMENT '授予的权限字典项',
    PRIMARY KEY (role_id, permission_id),
    KEY ix_role_permission_permission (permission_id),
    CONSTRAINT fk_role_permission_role FOREIGN KEY (role_id) REFERENCES sys_role (id),
    CONSTRAINT fk_role_permission_permission FOREIGN KEY (permission_id) REFERENCES sys_permission (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE biz_shop (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '店铺主键',
    tenant_id BIGINT NOT NULL COMMENT '所属租户',
    code VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '租户内店号',
    name VARCHAR(100) NOT NULL COMMENT '店铺显示名',
    enabled BOOLEAN NOT NULL DEFAULT TRUE COMMENT '是否开放访问',
    PRIMARY KEY (id),
    UNIQUE KEY uk_shop_tenant_code (tenant_id, code),
    UNIQUE KEY uk_shop_tenant_id (tenant_id, id),
    CONSTRAINT fk_shop_tenant FOREIGN KEY (tenant_id) REFERENCES sys_tenant (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE sys_user_shop (
    user_id BIGINT NOT NULL COMMENT '登录主体',
    tenant_id BIGINT NOT NULL COMMENT '授权所属租户',
    shop_id BIGINT NOT NULL COMMENT '同一租户内获准店铺',
    PRIMARY KEY (user_id, tenant_id, shop_id),
    KEY ix_user_shop_tenant_shop (tenant_id, shop_id),
    CONSTRAINT fk_user_shop_user FOREIGN KEY (user_id) REFERENCES sys_user (id),
    CONSTRAINT fk_user_shop_shop FOREIGN KEY (tenant_id, shop_id) REFERENCES biz_shop (tenant_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
