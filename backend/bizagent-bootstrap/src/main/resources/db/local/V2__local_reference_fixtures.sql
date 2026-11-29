-- 仅 local 启用的模拟租户、店铺、角色。用户口令通过本地配置注入后加密。
INSERT INTO sys_tenant (id, code, name) VALUES (1, 'ATLAS', '星河电商'), (2, 'BOREAL', '远山电商');

INSERT INTO biz_shop (id, tenant_id, code, name) VALUES
    (11, 1, 'MAIN', '星河旗舰店'), (12, 1, 'OUTLET', '星河奥莱店'),
    (21, 2, 'MAIN', '远山旗舰店'), (22, 2, 'OUTLET', '远山奥莱店');

INSERT INTO sys_role (id, tenant_id, code, name) VALUES
    (11, 1, 'OPERATOR', '运营人员'), (12, 1, 'SUPERVISOR', '运营主管'),
    (13, 1, 'TENANT_ADMIN', '租户管理员'), (14, 1, 'SUPPORT', '客服人员'),
    (21, 2, 'OPERATOR', '运营人员'), (22, 2, 'SUPERVISOR', '运营主管'),
    (23, 2, 'TENANT_ADMIN', '租户管理员'), (24, 2, 'SUPPORT', '客服人员');

INSERT INTO sys_permission (id, code, name) VALUES
    (1, 'shop:read', '读取本人店铺范围'),
    (2, 'dashboard:read', '读取获准店铺的经营工作台');

INSERT INTO sys_role_permission (role_id, permission_id) SELECT id, 1 FROM sys_role;
INSERT INTO sys_role_permission (role_id, permission_id)
    SELECT id, 2 FROM sys_role WHERE code IN ('OPERATOR', 'SUPERVISOR');
