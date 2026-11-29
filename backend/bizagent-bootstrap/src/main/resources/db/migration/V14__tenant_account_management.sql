-- 独立登记本租户的状态及版本。收回全部角色后，管理员仍能恢复该租户的授权。
CREATE TABLE sys_tenant_member (
    tenant_id BIGINT NOT NULL COMMENT '管理权限所在租户',
    user_id BIGINT NOT NULL COMMENT '全局登录主体，其他租户的状态保持独立',
    enabled BOOLEAN NOT NULL DEFAULT TRUE COMMENT '是否开放本租户访问',
    revision INT NOT NULL DEFAULT 0 COMMENT '拒绝覆盖并发提交的授权变更',
    PRIMARY KEY (tenant_id, user_id),
    CONSTRAINT fk_member_tenant FOREIGN KEY (tenant_id) REFERENCES sys_tenant (id),
    CONSTRAINT fk_member_user FOREIGN KEY (user_id) REFERENCES sys_user (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT INTO sys_tenant_member (tenant_id, user_id)
SELECT DISTINCT tenant_id, user_id FROM sys_user_role;

INSERT INTO sys_permission (code, name) VALUES ('iam:manage', '查看和维护本租户账号与预置业务授权');
INSERT INTO sys_role_permission (role_id, permission_id)
SELECT r.id, p.id FROM sys_role r JOIN sys_permission p ON p.code='iam:manage' WHERE r.code='TENANT_ADMIN';
