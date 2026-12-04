# BizAgent AI V1.0 交接文档

面向接手的开发或评审者。权威事实以 [进度](PROGRESS.md)、[决策记录](DECISIONS.md) 和 [最终验收](eval/FINAL-ACCEPTANCE.md) 为准，本文只做索引与操作指引。

2026-12-03 接手入口为受控候选清单和升级方案。18080 已切换至 `v1.0.0-rc20261203` 并通过零付费冒烟。12-01 的记录保留历史发布与修复经过。 [受控发布候选](deploy/FINAL-RC.md) · [升级与回滚](deploy/CONTROLLED-UPGRADE.md)

## 1. 当前状态

V1.0 功能开发与付费模型验收已结案。发布后的维护范围为必要缺陷修复、证据核对和源码学习。

| 项 | 值 |
| --- | --- |
| 核对基线 | `main` / `origin/main` @ `5764abb`（交接文档提交），修复与复验记录截至 `412c4be` |
| 运行入口 | `http://127.0.0.1:18080`（Nginx 同源），Jaeger `http://127.0.0.1:28086` |
| 运行方式 | Docker Compose，仅上述两个端口映射到回环地址 |
| 当前发布 | 18080 只读核对为 `v1.0.0-rc20261203`，`local`、`CONTROLLED`、`TEST_128`、RocketMQ |
| 受控候选 | `v1.0.0-rc20261203` 已完成 176 项测试与完整隔离镜像演练。 |
| 真实模式 | Qwen4-Max 实验性支持。柱图及切表通过，最终概览 `RESULT_FIELDS`，补货引用未执行。后续流式协议补丁有独立 196 项回归。 [真实验收](eval/QWEN4-EXPERIMENT.md) |
| 数据库版本 | 当前迁移上限为 Flyway V15，隔离回归库的 V15 迁移有 Maven 日志 |
| 发布后回归 | `mvn verify` 通过 124 项，含 40 项隔离 MySQL；另一次定向运行通过 6 项真实 Broker、MinIO、Milvus 集成用例 |
| GitHub Actions | `5764abb` 默认流程通过，包含后端、前端、镜像和同源 MySQL 冒烟。 [运行记录](https://github.com/YiMingGao688/BizAgent-AI/actions/runs/46567569888) |

## 2. 演示账号与数据

Compose 模拟账号的口令取自对应实例的 Git 忽略配置 `local-data/compose/<实例名>/release.env` 中的 `BIZAGENT_SEED_PASSWORD`。Windows 原生调试以该实例启动配置为准，本机账号提示见 `local-data/login-demo.txt`。

| 账号 | 角色 | 用途 |
| --- | --- | --- |
| `atlas.ops` | OPERATOR | 主讲人：经营问答、补货建议发起 |
| `atlas.supervisor` | SUPERVISOR | 审批补货草案 |
| `atlas.admin` | TENANT_ADMIN | 知识库上传、付费核对登记 |
| `atlas.support` | SUPPORT | 仅订单读取，用于演示越权被拒 |
| `boreal.ops` | 另一租户 OPERATOR | 演示跨租户不可见 |
| `boreal.admin` | 另一租户 TENANT_ADMIN | 管理远山租户的制度资料 |
| `shared.ops` | 双租户成员 | 演示租户切换 |

模拟台账有 4,522 笔订单和 64 个 SKU。导入两租户的样例后共有 10 份制度 PDF。`demo` 首次在隔离实例生成模拟回执，再次运行时使用同一实例保存的审批证据复用原回执。只读检查使用 `readback`。不同实例使用各自的 `BIZAGENT_RELEASE_EVIDENCE` 目录。 [业务数据口径](design/business-schema.md) · [部署指南](deploy/DEPLOYMENT.md)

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
| `cd0acc2` | 脚本 2 文件：并发断言、`real-core` 模式，以及检索策略筛选和评估数据摘要 |
| `412c4be` | 文档 6 文件：复验结论与遗留债务 |
| `5764abb` | 增加交接文档及 README 入口 |

## 4. 架构速览

七模块 Maven 聚合，模块化单体。`ArchitectureBoundaryTest` 用 `jdeps` 检查业务模块的静态依赖和公开包边界。共享 `common` 按允许列表访问，Agent 对 `business` 只允许 `api.query`。

```
common ← iam ← business / knowledge ← agent / execution
```

三个关键不变量，改动时必须维持：

1. **业务范围来自服务端**。业务请求的 `tenantId` 和 `shopId` 只用于和 Session 范围比对，错配返回 403。切换入口验证目标授权后才更新 Session，SQL 按服务端绑定范围查询。
2. **每次交付前复核授权**。普通任务读回用 `requireDelivery`。SSE 单帧在可写出口经 `deliver` 持会话互斥、权限及知识引用行锁复核后非阻塞写出。出口不可写时保留游标，下一次按当前权限复核。已进入响应出口的事件无法撤回。
3. **事实由 Java 计算**：模型只提议布局与工具选择，数字、引用、补货资格由服务端从本轮证据计算，GenUI 白名单渲染。

## 5. 推荐源码阅读顺序

1. `AgentTasks` → `AgentConversationController` → `AgentTaskStream`：受理、幂等、事件前授权与断流重放。
2. `BusinessHarness` → `ControlledBusinessModel` → 业务工具 / `KnowledgeRetrieval` / `SupplierMcpClient` → `AgentResultDecoder`：意图、工具、证据绑定与结果校验。
3. `KnowledgeService` → `KnowledgeIngestQueue` → `KnowledgeIngestWorker`：切页、向量批次、Milvus 写入与发布事务。
4. `IamAccessService` → `SessionAccessFilter` → `IamAuthority`：身份解析、会话互斥与行锁。
5. `ReplenishmentService` → `ReplenishmentAdvice`：草案、审批、执行幂等与审计。
6. 前端 `useAssistantWorkspace` → `SchemaRenderer`：SSE 绑定与 GenUI 白名单。

## 6. 常用命令

启动独立演示使用 README 中的 `bizagent-v1-control-demo`。原实例的切换按备份、隔离恢复和发布顺序操作。 `docker compose @c stop` 停止所选项目并保留数据。 [演示启动](../README.md#启动) · [升级步骤](deploy/CONTROLLED-UPGRADE.md)

以下命令用于隔离演示实例。`smoke` 会短时变更并恢复模拟账号授权，`demo` 首跑会写入模拟补货记录。其中 `$origin` 与 `$releaseEnv` 对应同一个隔离实例。

```powershell
node scripts/verify-release.mjs $origin $releaseEnv smoke
node scripts/verify-release.mjs $origin $releaseEnv demo
```

默认 `mvn -f backend/pom.xml verify` 可运行基础套件。隔离 MySQL 回归使用项目便携 MySQL 及对应的测试库，按本机私有配置注入 `BIZAGENT_IAM_TEST_DB_PASSWORD` 和 `BIZAGENT_IAM_TEST_LOGIN_PASSWORD`。MQ 集成测试另需 `BIZAGENT_MQ_TEST=true` 及真实中间件。 [测试前置条件](deploy/DEPLOYMENT.md#真实-mq-集成测试的前置条件)

## 7. 已知限制与技术债

| 优先级 | 事项 | 说明 |
| --- | --- | --- |
| P0 | 未公网部署 | 无服务器与域名授权，仅本机回环；HTTPS 配置位置已预留 |
| P1 | 真实检索负样本误召回 | 57 条冻结集使用真实 DENSE，召回 48/50，越权和退役版本返回为零。无关问题仅 2/4 返回空结果，全部负样本为 4/7。默认继续 DENSE，AUTO 仍为实验功能 |
| P1 | 真实 Qwen 动态布局 | 历史批次保留 `VIEW_UNKNOWN` 记录。Qwen4-Max 随后的柱图及切表通过，最终概览先在业务协议 `RESULT_FIELDS` 终止，补货引用未执行。 [实验验收](eval/QWEN4-EXPERIMENT.md) |
| P1 | IAM 管理能力不全 | 可维护已有租户成员，缺全局账号创建、管理员角色维护、IAM 专项审计 |
| P2 | 在途判断双路径 | `assess` 先抛异常、`evaluate` 又接受 `pending` 参数；正确但易漂移 |
| P2 | 待到货唯一约束 | 当前所有模拟补货单均为待到货。将来引入收货状态时需让唯一约束仅限制待到货行，允许保留多张历史完成单 |
| P2 | 跨标签页历史偏移 | 同一视图提交和旧历史分页已串行。其他标签页独立写入或授权变化仍可能影响偏移 |
| P2 | 旧拓扑 Milvus 卷 | `deploy/knowledge` 的历史卷曾在非正常停机后出现 `etcdserver: leader changed`，发布栈使用独立卷 |
| P2 | ECharts 包体积 | 图表块 533.92 kB（构建报告 gzip 181.49 kB），生产构建通过并保留体积告警 |

## 8. 真实验收归档与维护入口

付费验收环境已停止并保留卷与脱敏证据。后续使用受控模式复现业务、运行默认 CI 或学习源码。实验性模型协议、耗时和局限单独留档。 [真实验收](eval/QWEN4-EXPERIMENT.md) · [已知限制](KNOWN-LIMITATIONS.md)

## 9. 禁区

- `.workbuddy/`、`local-data/` 存项目数据与本地凭据，不得删除或提交。
- 生产或演示口令、模型密钥和服务令牌不得写入仓库、日志或审计表。付费核对使用规定格式的账单或工单编号，例如 `BILL-20261201-0001`。
- 表结构变更须新增 Flyway 迁移并保留已执行脚本。手工变更会造成环境间的表结构漂移，修改已执行脚本会触发 Flyway 校验和错误。
- `bizagent-quality` 隔离实例的卷是本轮修复的复验证据，需要时用 `docker compose start` 恢复，不要 `down --volumes`。
- 冻结期内不引入新依赖、中间件或架构调整。

## 10. 交接检查清单

- [ ] `docker compose @c ps -a` 的常驻服务均运行，配置了健康检查的服务为 `healthy`，两个初始化任务正常退出
- [ ] `http://127.0.0.1:18080/api/runtime` 返回 `release=v1.0.0-rc20261203`、`profile=local`
- [ ] `Invoke-WebRequest http://127.0.0.1:18080/api/runtime` 的 `X-BizAgent-Expected-Release` 与响应体 `release` 一致
- [ ] 用 `atlas.ops` 登录，工作台显示 840 / 1,000 / −16% 口径
- [ ] 对应隔离实例的 `smoke` 与 `demo` 均返回 0，或只读 `readback` 对得上原证据
- [ ] 核对现有工作区及已审查的拟提交差异，按授权处理正式 Git 操作
