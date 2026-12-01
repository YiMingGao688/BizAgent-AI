# BizAgent AI V1.0 核心数据关系

物理约束及字段以 [Flyway V1–V15](../../backend/bizagent-bootstrap/src/main/resources/db/migration) 为准。店铺及业务台账使用租户与店铺的组合范围。文档由 MySQL 控制当前版本的可见性，MinIO 保存原件并登记 SHA-256，Milvus 保存按版本区分的向量。下图以业务归属和查询关联为主，含部分逻辑关联。

```mermaid
erDiagram
  SYS_TENANT ||--o{ BIZ_SHOP : owns
  SYS_TENANT ||--o{ SYS_TENANT_MEMBER : authorizes
  SYS_USER ||--o{ SYS_TENANT_MEMBER : joins
  SYS_USER ||--o{ SYS_USER_ROLE : receives
  SYS_ROLE ||--o{ SYS_USER_ROLE : assigned_as
  SYS_ROLE ||--o{ SYS_ROLE_PERMISSION : grants
  SYS_PERMISSION ||--o{ SYS_ROLE_PERMISSION : referenced_by
  SYS_USER ||--o{ SYS_USER_SHOP : reaches
  BIZ_SHOP ||--o{ SYS_USER_SHOP : scoped_to
  BIZ_SHOP ||--o{ BIZ_ORDER : records
  BIZ_ORDER ||--|{ BIZ_ORDER_ITEM : contains
  BIZ_CATEGORY ||--o{ BIZ_PRODUCT : groups
  BIZ_PRODUCT ||--o{ BIZ_SKU : lists
  BIZ_SKU ||--o{ BIZ_ORDER_ITEM : sold_as
  BIZ_SKU ||--o{ BIZ_INVENTORY : snapshots
  BIZ_SHOP ||--o{ AGENT_CONVERSATION : scopes
  AGENT_CONVERSATION ||--o{ AGENT_TASK : runs
  AGENT_TASK ||--o{ AGENT_MESSAGE : contributes
  AGENT_TASK ||--o| AI_TRACE : correlates
  AI_TRACE ||--o{ AI_TRACE_STAGE : records
  AI_TRACE ||--o{ AI_MODEL_USAGE : measures
  SYS_TENANT ||--o{ KB_LIBRARY : owns
  KB_LIBRARY ||--o{ KB_DOCUMENT : contains
  KB_DOCUMENT ||--|{ KB_VERSION : versions
  KB_VERSION ||--o{ KB_CHUNK : segments
  KB_VERSION ||--o| KB_INGEST_TASK : ingests
  KB_INGEST_TASK ||--o{ KB_INGEST_OUTBOX : dispatches
  KB_VERSION ||--o{ KB_EMBEDDING_BATCH : checkpoints
  KB_VERSION ||--o{ KB_PAID_RETRY_REVIEW : reviews
  SYS_USER ||--o{ KB_PAID_RETRY_REVIEW : reviews
  AGENT_TASK ||--o{ EXEC_REPLENISHMENT_DRAFT : provides_evidence
  BIZ_REPLENISHMENT_POLICY ||--o{ EXEC_REPLENISHMENT_DRAFT : applies_to
  EXEC_REPLENISHMENT_DRAFT ||--o{ EXEC_REPLENISHMENT_SUBMISSION : deduplicates
  EXEC_REPLENISHMENT_DRAFT ||--o{ EXEC_REPLENISHMENT_AUDIT : audits
  EXEC_REPLENISHMENT_DRAFT ||--o| BIZ_REPLENISHMENT_ORDER : produces
```

- IAM 的 V14 `sys_tenant_member` 使用 `(tenant_id, user_id)` 作为主键。`enabled` 关闭本租户访问，`revision` 拒绝覆盖已更新的授权。角色与店铺变更整批保存，跨租户成员在其他租户的授权保持独立。 [IAM 表结构](iam-schema.md)
- 商品、订单、库存、覆盖区间及金额口径由经营模块管理。 [业务 ER 图及聚合查询](business-schema.md)
- 模型调用预算按租户、会话及分析任务复用 `ai_budget_guard`。路由策略保存在 `ai_route_policy`。技术调用记录用于核对模型用量及关联耗时。 [模型治理](../eval/MODEL-ROUTING.md)
- V15 `kb_embedding_batch` 按「版本 + 切片偏移」保存已返回且校验通过的向量与文本摘要，重试时复用，发布或清理后删除；`kb_paid_retry_review` 记录未知付费结果的人工核对人、原任务与新受理任务，外部编号只进入审计表。
