-- 本租户管理员管理策略，在已有经营授权的主管可逐次选模型。
INSERT INTO sys_role_permission (role_id,permission_id)
SELECT r.id,p.id FROM sys_role r JOIN sys_permission p
WHERE (r.code='TENANT_ADMIN' AND p.code='governance:manage')
   OR (r.code IN ('TENANT_ADMIN','SUPERVISOR') AND p.code='governance:select');
