-- 模拟规则与角色仅由 local profile 初始化。
INSERT INTO biz_replenishment_policy (tenant_id, version_code, enabled)
SELECT id, 'BIZAGENT-REPLENISH-V1', TRUE FROM sys_tenant WHERE code IN ('ATLAS', 'BOREAL');

INSERT INTO sys_role_permission (role_id, permission_id)
SELECT r.id, p.id FROM sys_role r JOIN sys_permission p
WHERE (p.code = 'replenishment:read' AND r.code IN ('OPERATOR', 'SUPERVISOR'))
   OR (p.code = 'replenishment:submit' AND r.code = 'OPERATOR')
   OR (p.code = 'replenishment:approve' AND r.code = 'SUPERVISOR');
