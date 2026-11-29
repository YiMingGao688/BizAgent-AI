-- 模拟知识可授权给本租户业务角色，只有管理员可上传、发布和撤销。
INSERT INTO sys_role_permission (role_id, permission_id)
SELECT r.id, p.id FROM sys_role r JOIN sys_permission p
WHERE (p.code = 'knowledge:read' AND r.code IN ('OPERATOR','SUPERVISOR','SUPPORT','TENANT_ADMIN'))
   OR (p.code = 'knowledge:manage' AND r.code = 'TENANT_ADMIN');
