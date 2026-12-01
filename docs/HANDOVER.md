# BizAgent AI V1.0 交接文档

面向接手的开发或评审者。权威事实以 [进度](PROGRESS.md)、[决策记录](DECISIONS.md) 和 [最终验收](eval/FINAL-ACCEPTANCE.md) 为准，本文只做索引与操作指引。

## 1. 当前状态

V1.0 功能范围已冻结，不再新增功能与技术栈。冻结后只做必要缺陷修复与已有能力实测。

| 项 | 值 |
| --- | --- |
| 分支与版本 | `main` @ `412c4be`，发布标识 `v1.0.0-r13fix` |
| 运行入口 | `http://127.0.0.1:18080`（Nginx 同源），Jaeger `http://127.0.0.1:28086` |
| 运行方式 | Docker Compose，仅上述两个端口映射到回环地址 |
| 数据库版本 | Flyway V15（`bizagent_local` 与发布库均已迁移） |
| 后端测试 | 130 项通过（124 常规 + 6 项真实 Broker/MinIO/Milvus） |

## 2. 演示账号与数据

账号口令不写入仓库，见本机 `local-data/login-demo.txt` 第二行，六个模拟账号共用。

| 账号 | 角色 | 用途 |
| --- | --- | --- |
| `atlas.ops` | OPERATOR | 主讲人：经营问答、补货建议发起 |
| `atlas.supervisor` | SUPERVISOR | 审批补货草案 |
| `atlas.admin` | TENANT_ADMIN | 知识库上传、付费核对登记 |
| `atlas.support` | SUPPORT | 仅订单读取，用于演示越权被拒 |
| `boreal.ops` | 另一租户 OPERATOR | 演示跨租户不可见 |
| `shared.ops` | 双租户成员 | 演示租户切换 |

演示数据为模拟台账：约 4,500 笔订单、64 个 SKU、10 份制度 PDF。重复演示会产生新的补货单，重置方式见 `deploy/DEPLOYMENT.md`。

## 3. 本次任务完成了什么

### 3.1 复验发布后的未提交改动

发布提交 `812d5a1` 之后仍有 32 个文件未提交且未被验证。本轮完成编译、全量测试、全新卷部署与五条演示复验，随后提交为 5 个逻辑提交。

### 3.2 发现并修复两个真实缺陷

| 缺陷 | 影响 | 修复 |
| --- | --- | --- |
| `mq-topics` 启动竞态 | 全新卷首次部署时 `BizAgentKnowledgeIngest` 主题丢失，知识入库全部阻塞。根因：只依赖端口健康、`mqadmin` 失败也返回 0 | 改为等 Broker 注册 → 建主题 → 确认 NameServer 路由可见，带重试与非 0 退出 |
| 演示脚本并发断言依赖时序 | 断言要求两个并发审批响应回执相同，只在请求串行化时成立，导致误报失败 | 改为状态白名单 + 非空回执一致性 + 串行复核 |

### 3.3 提交内容（5 个提交）

| 提交 | 职责 |
| --- | --- |
| `af41a10` | 后端 29 文件：`IamAuthority` 边界、SSE 单事件串行交付、V15 向量批次恢复与人工核对、在途资格数据库化、历史游标、架构边界测试 |
| `90cf49e` | 前端 4 文件：分页游标、核对入口 |
| `c46ca94` | 部署 1 文件：`mq-topics` 完成条件 |
| `cd0acc2` | 脚本 2 文件：并发断言、`real-core` 模式 |
| `412c4be` | 文档 6 文件：复验结论与遗留债务 |

## 4. 架构速览

七模块 Maven 聚合，模块化单体。依赖方向由 `ArchitectureBoundaryTest` 以 `jdeps` 强制：跨模块只能引用对方 `api` 包。

```
common ← iam ← business / knowledge ← agent / execution
```

三个关键不变量，改动时必须维持：

1. **范围只用于比对**：请求里的 `tenantId`/`shopId` 不生效，只与 Session 核验结果比对，错配返回 403；SQL 一律以服务端绑定范围约束。
2. **每次交付前复核授权**：普通读回用 `requireDelivery`，SSE 每个事件用 `deliver`——在会话互斥与权限行锁内复核后才写出，撤权提交会阻塞到当前事件进入响应之后。
3. **事实由 Java 计算**：模型只提议布局与工具选择，数字、引用、补货资格由服务端从本轮证据计算，GenUI 白名单渲染。

## 5. 推荐源码阅读顺序

1. `AgentTasks` → `AgentConversationController` → `AgentTaskStream`：受理、幂等、事件前授权与断流重放。
2. `BusinessHarness` → `ControlledBusinessModel` → 业务工具 / `KnowledgeRetrieval` / `SupplierMcpClient` → `AgentResultDecoder`：意图、工具、证据绑定与结果校验。
3. `KnowledgeService` → `KnowledgeIngestQueue` → `KnowledgeIngestWorker`：切页、向量批次、Milvus 写入与发布事务。
4. `IamAccessService` → `SessionAccessFilter` → `IamAuthority`：身份解析、会话互斥与行锁。
5. `ReplenishmentService` → `ReplenishmentAdvice`：草案、审批、执行幂等与审计。
6. 前端 `useAssistantWorkspace` → `SchemaRenderer`：SSE 绑定与 GenUI 白名单。

## 6. 常用命令

```powershell
# 启动完整栈（首次需 init-compose 生成独立凭据）
node scripts/init-compose.mjs bizagent-final v1.0.0-r13fix 18080 28086
$c = @('-p','bizagent-final','--env-file','local-data/compose/bizagent-final/release.env','-f','deploy/compose.yaml','-f','deploy/compose.full.yaml')
docker compose @c build backend web minio
docker compose @c up --no-build -d --wait --wait-timeout 300

# 同源冒烟与五条演示
node scripts/verify-release.mjs http://127.0.0.1:18080 local-data/compose/bizagent-final/release.env smoke
node scripts/verify-release.mjs http://127.0.0.1:18080 local-data/compose/bizagent-final/release.env demo

# 停止（保留卷）与彻底重置（删卷，慎用）
docker compose @c stop
docker compose @c down --volumes
```

后端测试需要先启动项目便携 MySQL（`backend/scripts/start-local-mysql.ps1`，要求 PowerShell 7）。测试凭据从 `local-data/mysql/instance-private.json` 读取，注入 `BIZAGENT_IAM_TEST_DB_PASSWORD` 与 `BIZAGENT_IAM_TEST_LOGIN_PASSWORD` 后执行 `mvn -f backend/pom.xml verify`。MQ 集成测试另需 `BIZAGENT_MQ_TEST=true` 及真实中间件，前置条件见 [部署指南](deploy/DEPLOYMENT.md)。

## 7. 已知限制与技术债

| 优先级 | 事项 | 说明 |
| --- | --- | --- |
| P0 | 真实 Qwen 主链未验收 | 缺额度授权。`verify-release.mjs real-core` 已就绪，拿到额度即可执行 |
| P0 | 未公网部署 | 无服务器与域名授权，仅本机回环；HTTPS 配置位置已预留 |
| P1 | KB-03 召回未达标 | Recall@5 80%，目标 90%；默认 DENSE，AUTO 为实验功能 |
| P1 | IAM 管理能力不全 | 可维护已有租户成员，缺全局账号创建、管理员角色维护、IAM 专项审计 |
| P2 | 在途判断双路径 | `assess` 先抛异常、`evaluate` 又接受 `pending` 参数；正确但易漂移 |
| P2 | 唯一索引缺 status 维度 | `uk_replenishment_pending_sku` 不含状态，引入收货状态时会阻断同 SKU 二次补货 |
| P2 | SSE 事务内写网络 | 慢客户端会延长行锁持有；演示并发无影响，生产需评估连接池 |
| P2 | 历史游标不回退 | 源记录读完后游标置空，同会话长用后需刷新才能翻早期消息 |
| P2 | 旧拓扑 Milvus 卷 | `deploy/knowledge` 的历史卷多次非正常停机后启动必现 `etcdserver: leader changed`，只影响历史测试向量 |
| P2 | ECharts 包体积 | 已按需引入，533.92 kB（gzip 181.49 kB）仍超阈值，缩减需换库 |

## 8. 拿到模型额度后的操作

1. 确认 `DASHSCOPE_API_KEY` 注入运行环境，且账户有 `qwen-plus` 与 `text-embedding-v4` 额度。
2. 在**隔离实例**执行 `node scripts/verify-release.mjs http://127.0.0.1:18120 <release.env> real-core`，该模式强制校验 `DASHSCOPE` 与 `QWEN3_V4_1024`，并拒绝可控模型。
3. 结果写入 `real-core-<port>.json`，据此更新 [最终验收](eval/FINAL-ACCEPTANCE.md) 的 P0 条目与 [进度](PROGRESS.md)。
4. 真实调用会产生费用与不可重复的供应商账单，只在获准额度内运行，不要进入默认 CI。

## 9. 禁区

- `.workbuddy/`、`local-data/` 存项目数据与本地凭据，不得删除或提交。
- 生产/演示口令、模型密钥不得写入仓库、日志或审计表；付费核对编号有格式校验并拒绝 `sk-` 前缀。
- 表结构变更必须走 Flyway 迁移，不要在客户端手工 `ALTER`，否则启动时 checksum 校验失败。
- `bizagent-quality` 隔离实例的卷是本轮修复的复验证据，需要时用 `docker compose start` 恢复，不要 `down --volumes`。
- 冻结期内不引入新依赖、中间件或架构调整。

## 10. 交接检查清单

- [ ] `docker compose @c ps` 全部 `healthy`，`mq-topics` 与 `state-permissions` 为 `exited(0)`
- [ ] `http://127.0.0.1:18080/api/runtime` 返回 `release=v1.0.0-r13fix`、`profile=local`
- [ ] `curl -I http://127.0.0.1:18080/` 带 `X-BizAgent-Expected-Release` 且与 runtime 一致
- [ ] 用 `atlas.ops` 登录，工作台显示 840 / 1,000 / −16% 口径
- [ ] `smoke` 与 `demo` 均返回 0
- [ ] `git status` 干净，`main` 与 `origin/main` 一致
