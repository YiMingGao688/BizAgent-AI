# BizAgent AI V1.0 最终部署与验收

## 运行基线

本地入口 `http://127.0.0.1:18080`，Jaeger `http://127.0.0.1:28086`。Windows 11、物理内存 15.69 GiB，在 Docker Desktop WSL 2 的 Linux 容器验证。Docker Engine 29.5.3、Compose 5.1.4，Linux VM 内存上限约 7.59 GiB。发布标识 `v1.0.0`（发布后修复为 `v1.0.0-r13fix`）。试验隔离项目使用本地固定业务事实、`CONTROLLED`、`TEST_128`、FIXED 和 DENSE。真实供应商请求为零。

完整方案中 Nginx、Spring Boot、MySQL、MinIO、Milvus、RocketMQ NameServer 与 Broker/Proxy、独立 MCP、Jaeger 运行。RocketMQ 的初始化和数据卷准备服务执行成功后退出。轻量方案运行 Nginx、应用及 MySQL。公网、独立 Linux 服务器和外层 TLS 入口待独立验收。

## 五条可重复演示

先按 [部署指南](../deploy/DEPLOYMENT.md) 启动完整方案。在项目根目录执行 `node scripts/verify-release.mjs http://127.0.0.1:18080 local-data/compose/bizagent-final/release.env demo`。首次验证使用模拟资料和隔离库，再次运行复用演示知识库及已确认的回执。

| 场景 | 角色与实测结果 |
| --- | --- |
| 多轮经营分析 | `atlas.ops` 查询 SKU-A 库存，再问“那它还能卖几天？”和“它最近销量下降了多少？”。分别核对 20 件、1.17 天、近七日 120 件与前期 240 件。原会话恢复三轮记录。 [三轮对话](../design/final-multi-turn.png) |
| 动态图表与表格 | 问最近七日销量并要求柱状图，再要求换成表格。同一绑定证据得到两期 840 件、1,000 件。页面还原白名单 `bar`、`table`。 [动态 UI](../design/final-generative-ui.png) |
| PDF 异步入库与引用 | `atlas.admin` 管理知识库，两租户各五份 PDF 通过真实 RocketMQ 入库；验证 MinIO 原件摘要、Tika 物理页和 Milvus 检索。`atlas.ops` 可打开《补货制度.pdf》版本 1 第 2 页。 [知识中心](../design/final-knowledge.png) |
| 合并业务、制度及 MCP 分析 | 库存、商品贡献、RAG、MCP 四个工具完成调用。制度低库存预警线 3 天，独立 MCP 提供模拟供应商交期 5 个自然日、周供货 240 件。Java 根据 1.17 天覆盖判断交付前的预测断货风险。 [联合问答](../design/final-rag-mcp.png) · [Trace](../design/final-trace.png) |
| 人工审批及执行 | `atlas.ops` 生成 100 件建议、确认提交。`atlas.supervisor` 审批后只产生一张模拟待到货单。已核实本人审批返回 403、回执及审计有且仅有一条成功建单记录。 [回执与审计](../design/final-replenishment.png) |

经营台账与账号管理页面可独立复现。 [登录](../design/final-login.png) · [工作台](../design/final-dashboard.png) · [商品](../design/final-products.png) · [订单](../design/final-orders.png) · [库存](../design/final-inventory.png) · [账号授权](../design/final-iam.png) · [模型治理](../design/final-governance.png)

## PRD 与安全验收

| 项目 | 状态 | 实测范围 |
| --- | --- | --- |
| A01 权限与隔离 | 通过 | 真实 MySQL 执行 V14。校验匿名、错密码、CSRF、同店跨租户与同租户跨店。IAM 禁止越权授权和覆盖旧版本。停用单租户账号时旧会话 401，停用共用账号的星河授予不影响远山。 |
| A02 指标一致 | 通过 | 工作台样例 840、1,000、−160、−16%，SKU-A −120 件。隔离 MySQL 回归核对账表、真实零值、无覆盖和缺库存。 |
| A03 制度与恶意内容 | 通过 | 真实原件及检索得到第 2 页；有效政策出 100 件建议。自动化保留过期政策、注入与无证据的拒绝反例。 |
| A04 审批与并发 | 通过 | Compose 提交及审批得一张待到货单，原单及状态可恢复。自动化复核同店同 SKU 并发、驳回、过期和参数变化。 |
| A05 失败恢复 | 通过 | 隔离 MySQL 注入写入失败及结果未知。Docker 实测 Broker 与应用停机恢复，备份恢复读取同一回执。 |
| A06 UI 协议 | 通过，可控模型 | 浏览器加载柱状图和表格，回放已绑定的数据。自动化复核伪造证据、非法组件、参数与动作。真实供应商结果见遗留事项。 |
| A07 分析、重连及负载 | 通过，可控模型 | 5 并发 50 次达到 PRD 时限；`Last-Event-ID` 从原任务下一事件续读，MySQL 该任务仍仅有原来的两次模型交互。模型异常时工作台继续可用。 |
| A08 申请幂等 | 通过 | 三次同意图提交复用原草案；隔离 MySQL 验证并发及冲突。同店同 SKU 一张在途单。 |
| A09 历史与 SSE 撤权 | 通过 | 既有自动化覆盖进行中 SSE、切店、撤销工具权限、历史与 Memory。Compose 跨租户 SSE 404、跨店 403，旧登录停用后 401。 |
| A10 政策与服务异常 | 通过 | 自动化复核知识服务不可用、首次提交暂停、规则失效和未核明写入的停止路径。 |
| A11 工具边界 | 通过 | 运行时工具、Schema 与调度执行白名单，模型只能使用批准的业务参数。MCP 为独立只读服务，文件、Shell、任意 SQL 和任意 HTTP 未向 Agent 开放。 |
| MVP 0.2、1.0 中真实 Qwen 专项 | 证据不足 | 第十二轮真实 Qwen 单工具库存和库存卡已完成。PRD 要求的真实 Qwen 七天分析、从 Qwen 分析到补货回执的整链路缺少复测，当前 Compose 演示使用可控模型。 |

Nginx 同源登录、Session Cookie、CSRF、静态资源缓存和后端停机 JSON `503` 有本机复测证据。SSE 确认 `X-Accel-Buffering: no`，浏览器收到工具状态和结果，页面刷新恢复历史。暂停隔离 Milvus 期间，通过 Nginx 在第 5.514 秒收到注释心跳，工作台仍返回 840 件。外层代理的 HTTPS 和长期空闲连接需要部署环境复测。PDF 入口限制大小并校验文件。生成式 UI 无任意 HTML 和脚本接口。凭据检查扫描 Git 候选工作区和三个本地 checkpoint 的文本对象，常见供应商密钥、私钥、敏感常量及长 Bearer 均无命中。没有业务提交记录，凭据文件和备份由 Git 忽略。独立服务数据端口只在内部网络，Jaeger 仅本机诊断。

## 性能、质量和资源

同一台本机、完整 Compose、五个登录会话、各十次固定经营查询与单工具问答。P95 使用最近秩。受理事件时长从提交任务开始计，包含同源转发和 SSE 订阅。

| 操作 | P50 / P95 / 最大 | PRD 标准 |
| --- | --- | --- |
| 工作台 | 21 / 58 / 64 ms | P95 ≤ 1,000 ms，通过 |
| POST 分析受理 | 80 / 108 / 115 ms | 记录接口延迟 |
| SSE 受理事件 | 105 / 135 / 141 ms | P95 ≤ 2,000 ms，通过 |
| 单工具完整问答 | 548 / 763 / 765 ms | 终态 ≤ 45 s、工具 ≤ 8，通过 |

- RocketMQ 发放与入库使用真实中间件。首批从首次受理到全部发布 13.893 秒，10/10，约 0.72 份/秒。停机观察到 1 项已持久化积压，`QUEUED/PENDING` 时累计 5 次中继发送尝试。恢复后同一版本 `READY/DONE`，共 6 次发送尝试且只领取一次。原件摘要一致。增加容器停止信号转发后，Broker/Proxy 和 NameServer 按序正常退出，共 40.178 秒，重启读回通过。历轮故障注入与 MQ 四项旧拓扑测试参见 [第十一轮证据](KNOWLEDGE-MQ.md)。
- 冻结集运行 57 条 × 5 策略。DENSE 的 Recall@5 28%、MRR@5 27%、P95 90 ms、综合负样本拒绝 7/7。BM25 与三档融合的 Recall@5 均 80%，负样本拒绝 4/7，P95 69–146 ms。未配置 Rewrite/Rerank 时调试返回对应降级状态。失效版本和越权数据返回为零。第十二轮同快照为 3/7，本轮采用独立集合。此轮测试向量的结果低于 KB-03 的 90% 目标，真实语义质量继续按实测评估。默认继续 DENSE。
- 资源快照共约 2.02 GiB 容器计量内存、合计约 33% 单核口径 CPU，MySQL 535.5 MiB、应用 473.1 MiB、Broker 468.8 MiB、Milvus 167.1 MiB。五个数据卷在 `docker system df` 中合计约 4.37 GB，其中 Jaeger 2.283 GB、Broker 1.697 GB。压缩快照 15.71 MiB。宿主 C 盘当时可用 54.27 GiB。
- 前端生产包的入口 JS 约 172.43 kB，构建报告 gzip 64.94 kB；路由按需载入图表包约 533.92 kB，构建报告 gzip 181.49 kB。Vite 保留大包警告。页面截图验证了 1440 与 1920 桌面，ECharts 保持已验证的分块。
- 此轮实际供应商用量与费用均为零。历史 `qwen-plus` 成功库存闭环两次调用，输入 4,104、输出 81、3.621 秒、估算 ¥0.0034452；历史异步 `text-embedding-v4` 一次 196 输入 Token、831 ms、估算 ¥0.000098。 [真实调用和前两次失败](MCP-OBSERVABILITY.md)

## 恢复与自动化证据

在 `bizagent-final` 停机后对五个卷做冷归档及 SHA-256 校验，再恢复到 `bizagent-restore`。隔离入口 18082 实际读回三轮会话、同一补货回执、原始 PDF、Milvus 第 2 页结果及全部 19 个历史 Jaeger spans。恢复后补货单总数 1。恢复实例结束后停止，主实例恢复 18080。延长退出窗口后，MySQL 和 Jaeger 计划停机正常退出。Milvus 2.6.27 在一次停机中记录 `context canceled` 并以 134 退出，重启后原集合、PDF 引用及业务读回均通过。

Maven `verify` 在本机隔离库通过 124 项，启用真实中间件后 6 项 MQ 用例实际执行，合计 130 项、失败 0。此前四项旧拓扑 MQ 用例的具体结果保存在 [第十二轮记录](MCP-OBSERVABILITY.md)，发布后修复的复验见下节。前端类型检查和生产构建通过，Edge 记录 11 条浏览器 SSE 事件、14 张实拍及零意外页面错误。GitHub Actions 配置在本地检查并执行了等效命令，尚无 GitHub 托管运行记录。复现命令见 [部署指南](../deploy/DEPLOYMENT.md)。

## 发布后修复复验（2026-12-01）

发布提交之后仍有一批未提交改动，本轮在隔离实例 `bizagent-quality`（18120）上完成编译、测试与部署复验，随后把发布实例升级到同一构建。

| 项目 | 结果 |
| --- | --- |
| 后端测试 | 隔离回归库 124 项通过；`BIZAGENT_MQ_TEST=true` 时 6 项 MQ 用例在真实 Broker、MinIO、Milvus 上执行并通过，合计 130 项 |
| 权限与交付 | 新增交付期撤权用例：撤权提交被阻塞至当前事件写出（400 ms 超时），随后同一任务返回 403；历史游标在整页失效引用下仍能推进 |
| 全新卷部署 | `down --volumes` 后 82 秒就绪；修复 `mq-topics` 竞态后两个主题路由可见，后端零次消费者等待 |
| 五条演示 | 通过。10 份 PDF 异步入库 12.9 秒；概览先返回店铺事实，选定 SKU 后建议 100 件；执行后追问为 `PENDING_REPLENISHMENT` 且无数量 |
| 并发审批 | 一次响应 `APPROVED`（无回执）、一次 `EXECUTED`（有回执）；随后读回同一回执；审计 SUBMITTED / DENIED / APPROVED / CLAIMED / EXECUTED 各 1 条 |
| 数据库对账 | 模拟单 1 张（待到货、100 件）、提交记录 1 条、知识版本 10 个 `TEST_128` |
| 性能 | 工作台 P95 64 ms；受理 P95 114 ms；首事件 P95 162 ms；完整单工具问答 P95 807 ms |
| 前端 | 类型检查与生产构建通过；入口 172.43 kB（gzip 64.95 kB），图表块 533.92 kB（gzip 181.49 kB） |

证据位于 `backend/target/round13-resume/`（`maven-verify-clean.log`、`maven-mq-2.log`、`compose-up.log`、`verify-smoke.log`、`verify-demo.log`、`verify-benchmark.log`、`demo-18120.json`）。

脱敏原始证据保存在本机 `backend/target/round13-acceptance/`。主要文件为 `verify-final.log`、`frontend-build.log`、`smoke-18080.json`、`demo-18080.json`、`performance.json`、`browser.json`、`heartbeat.json`、`database-observations.txt`、`broker-pending-and-batch.txt`、`broker-recovered.json`、`restored-readback.json`、`restored-trace.txt`、`container-resources.txt`、`rag/metrics-test-holdout.json` 与 `source-audit.json`。

## 遗留事项与冻结

| 优先级 | 事项及影响 |
| --- | --- |
| P0 验收缺口 | 真实 Qwen 七天分析和从真实 Qwen 到模拟回执仍需新额度。当前本机可重复交付可控链路，PRD 中对应真实模型条目保持未通过验收。公网 TLS 与生产账号须在获授权部署后核验。 |
| P1 功能或质量 | 真实多轮、真实柱表切换、Qwen 自主组合 MCP/RAG 和跨供应商降级仍缺足够证据。KB-03 的质量目标未达到，AUTO 继续为实验功能。IAM 当前可维护已有租户成员，创建全局账号、维护管理员角色和 IAM 专项审计仍属后续管理范围。6 项 MQ 集成测试需要真实 Broker、MinIO、Milvus 以及预建的 `bizagent_r11_mq` 向量库，默认 CI 跳过。 |
| P2 运维与体验 | 保留 ECharts 包体积告警和 Milvus 单机退出异常记录。旧拓扑 `bizagent-knowledge` 的数据卷在多次非正常停机后启动必现 `etcdserver: leader changed` panic，只影响历史测试向量，发布栈使用独立数据卷。同源响应仍重复一个 `X-Content-Type-Options` 头（后端与 Nginx 各发一次），无安全影响。外层反向代理的空闲超时、真实服务器性能、异机备份和监控告警仍需独立验证。单节点方案的恢复依赖停机备份。 |

V1.0 功能范围冻结。后续只处理必要缺陷、积累已有功能实测证据及开展源码学习和求职准备。

## 源码学习顺序

1. [经授权受理分析任务及工作线程](../../backend/bizagent-agent/src/main/java/com/bizagent/agent/service/AgentTasks.java) → `AgentConversationController` → `AgentTaskStream`。看请求幂等、每个事件前的授权与断流重放。
2. [创建一次 Harness 与工具白名单](../../backend/bizagent-agent/src/main/java/com/bizagent/agent/harness/BusinessHarness.java) → `RoutedModel` → Java 业务工具、`KnowledgeRetrieval` 与 `SupplierMcpClient` → `AgentResultDecoder`。
3. [知识 Outbox 与领取状态机](../../backend/bizagent-knowledge/src/main/java/com/bizagent/knowledge/service/KnowledgeIngestQueue.java) → `KnowledgeIngestWorker` → MinIO、页码切片、Milvus 与发布事务。
4. [补货草案、审批和执行](../../backend/bizagent-execution/src/main/java/com/bizagent/execution/service/ReplenishmentService.java) → IAM 锁定和事实复核 → 本地事务创建模拟订单与审计。
5. [Vue 白名单渲染](../../frontend/src/features/assistant/ui/SchemaRenderer.vue) → `useAssistantWorkspace` 的 SSE 与历史绑定 → 已验证的业务图表或降级展示。
