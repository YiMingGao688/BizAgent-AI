# BizAgent AI V1.0 最终部署与验收

## 2026-12-03 受控发布结论

- `v1.0.0-rc20261203` 为 `CONTROLLED / TEST_128` 受控候选。176 项通过、0 项跳过，含 44 项 MySQL/IAM 与 6 项真实 RocketMQ 集成。前端 3 项回归与构建、完整隔离部署、Nginx/SSE 慢连接与撤权、旧历史读回和 V14→V15 恢复通过。2026-12-04 已在本机 18080 完成切换。最终零付费冒烟核对登录与权限、工作台、历史图表、企业制度、SSE 重连、RocketMQ 和审批回执，恢复前后业务数据校验一致。 [发布版本清单](../deploy/FINAL-RC.md)
- Qwen4-Max 真实柱状图、显式换表和同会话自然语言切表均有通过证据。最后的多工具空帧补丁在独立源快照上通过 196 项回归并完成真实工具链。概览最终答复触发 `RESULT_FIELDS`，补货引用未开始。真实支持维持实验性。 [完整真实结果](QWEN4-EXPERIMENT.md)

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
| A06 UI 协议 | 可控模型通过，真实动态布局未通过 | 浏览器加载柱状图和表格，回放已绑定的数据。自动化复核伪造证据、非法组件、参数与动作。真实 Qwen 主链三轮均在布局白名单处安全降级。 |
| A07 分析、重连及负载 | 通过，可控模型 | 5 并发 50 次达到 PRD 时限；`Last-Event-ID` 从原任务下一事件续读，MySQL 该任务仍仅有原来的两次模型交互。模型异常时工作台继续可用。 |
| A08 申请幂等 | 通过 | 三次同意图提交复用原草案；隔离 MySQL 验证并发及冲突。同店同 SKU 一张在途单。 |
| A09 历史与 SSE 撤权 | 通过 | 既有自动化覆盖进行中 SSE、切店、撤销工具权限、历史与 Memory。Compose 跨租户 SSE 404、跨店 403，旧登录停用后 401。 |
| A10 政策与服务异常 | 通过 | 自动化复核知识服务不可用、首次提交暂停、规则失效和未核明写入的停止路径。 |
| A11 工具边界 | 通过 | 运行时工具、Schema 与调度执行白名单，模型只能使用批准的业务参数。MCP 为独立只读服务，文件、Shell、任意 SQL 和任意 HTTP 未向 Agent 开放。 |
| MVP 0.2、1.0 中真实 Qwen 专项 | 业务主链通过 | 华北 2 的真实 Qwen 自主完成七天分析、补货建议、人工审批后的模拟回执和在途复查。动态布局单列 A06。当前发布 Compose 保留可控演示。 |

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

发布后修复的本机 `mvn verify` 通过 124 项，其中 40 项使用隔离 MySQL。另一次定向运行在真实 Broker、MinIO 和 Milvus 上通过 6 项 MQ 用例，两次合计 130 项、失败 0。前端类型检查和生产构建通过。首轮本机验收的 Edge 记录含 11 条 SSE 事件、14 张实拍及零意外页面错误。GitHub `5764abb` 默认流程的 Maven、前端、镜像和同源 MySQL 冒烟通过，手动启用的完整基础设施步骤跳过。 [GitHub Actions](https://github.com/YiMingGao688/BizAgent-AI/actions/runs/46567569888) · [部署指南](../deploy/DEPLOYMENT.md)

## 发布后修复复验（2026-12-01）

首发后的修复在隔离实例 `bizagent-quality`（18120）完成编译、测试与部署复验，随后把发布实例升级到同一构建。2026-12-01 只读复核 `18080/api/runtime`，确认发布标识为 `v1.0.0-r13fix`，运行配置为 `CONTROLLED`、`TEST_128` 和 RocketMQ。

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

## 冻结期四项复验（2026-12-01）

| 项目 | 本机结果 |
| --- | --- |
| SSE 背压 | 使用真实 HTTP、隔离 MySQL 和测试 Servlet 输出阀复现慢客户端。旧版 6 个慢订阅占满 6 个 Hikari 连接，1,508 ms 时经营查询、撤权和审批仍未完成。修复后同一连接池在背压点占用 0/6，三项在 113 ms 内完成；恢复写入后旧事件未交付，重连为 403，审批只登记一张模拟单。原撤权锁回归通过。 |
| 同源代理 | 新镜像在隔离 Nginx 实例中验证断线重连和受理幂等。单次可控库存查询首业务事件 464 ms，含断线续读约 1,444 ms 到终态，共 6 个顺序事件。 |
| 真实 Compose | 镜像构建及独立完整实例启动通过。零额度探针返回 `dashscope / UNAVAILABLE`、`text-embedding-v4` 和 `rocketmq`，与现有 `CONTROLLED / TEST_128` 演示分离，五个持久化卷独立。真实供应商调用 0 次。 |
| 历史和审计 | 前端两个异步时序用例及生产构建通过。隔离真实 MQ 用例覆盖 9 类非法编号返回 400、审计零写入、普通运营 403 和合法核对只落一条审计。 |

后端 125 项主套件和 6 项独立 MQ 套件通过。记录位于本机 `backend/target/freeze-fixes/` 的 `sse-before.log`、`maven-verify.log`、`mq-verify.log`、`smoke-18131.json` 和 `compose-runtime.json`。

## 真实模型最终验收（2026-12-01）

本次验收部分通过。Qwen 经营分析至模拟补货回执、Embedding 冻结集召回与数据隔离达到目标。真实动态布局与负样本拒答仍未通过。

| 验收项 | 实测结果 |
| --- | --- |
| Qwen 七天分析 | 在未指定 SKU 的原问题上自主调用统计、趋势、销量贡献工具。两次供应商请求，输入 5,097、输出 227 Token，首事件 235 ms，终态 7.165 秒。基准日 2026-11-27，本期 840 件、对照期 1,000 件，减少 160 件（16%）。SKU-A 120 对 240 件，贡献 −120 件。两期支付金额 ¥35,516、¥40,500，订单数各 168，客户数各 157，14 个日金额与隔离 MySQL 独立查询一致。 |
| 真实政策与补货 | RocketMQ、MinIO、Milvus 完成《补货制度.pdf》真向量入库，2 页、2 个切片，原件 SHA-256 一致。生效规则在第 2 页，预警覆盖 3 天、目标覆盖 7 天。SKU-A 可售 20 件、近七日销量 120 件、覆盖 1.17 天，Java 算出补货 100 件。 |
| 主管审批与在途复查 | 三次同键提交复用草案，操作员自审 403，主管并发只生成模拟单 `SIM-6d1d97aa-41a2-4b34-9106-a52b245d68b9`。数据库为一张 100 件待到货单和一条 `EXECUTED` 审计。重复批准返回同一回执，跨租户读取 404。再问返回 `PENDING_REPLENISHMENT`，建议数量为空。补货建议和在途复查的终态耗时分别为 9.561、8.530 秒。 |
| 真实生成式 UI | 三轮的 `EVIDENCE` 均为 `OK`，三轮的布局均为 `DEGRADED/UI_SCHEMA_REJECTED`。应用原因是 `VIEW_UNKNOWN at ui.nodes[0]`，保留已验证事实和回退展示。本次未追加模型请求复测。 |
| 全量真实 Embedding | 独立 1,024 维集合中发布 23 个 PDF 版本（22 生效、1 退役），运行冻结的 57 条 DENSE 检索。Recall@5 96%（48/50），MRR@5 0.862，Precision@5 19.2%，P50/P95 为 221/350 ms。23 次入库和 57 次查询有 80 个不同的供应商回执标识。 |
| 负样本与安全 | 全部负样本空结果 4/7，其中无关问题 2/4。h47（火星轨道偏心率）和 h50（无意义编号）返回无关命中，h52 返回授权范围内的无关证据。h02、h30 未召回标注页。退役文件和越权库各返回 404，运营调试返回 403，所有阶段对越权和退役版本的数据交付为 0。 |

| 供应商阶段 | 出站 / 授权 | 实际输入 / 输出 Token | 按原价核算 / 预算 |
| --- | ---: | ---: | ---: |
| `qwen-plus` 主链 | 6 / 12 | 15,959 / 875 | ¥0.0145172 / ¥0.35 |
| `text-embedding-v4` 主链 | 3 / 5 | 280 / 0 | ¥0.0001400 / ¥0.01 |
| `text-embedding-v4` 冻结集 | 80 / 80 | 5,972 / 0 | ¥0.0029860 / ¥0.05 |
| 合计 | 89 / 97 | 22,211 / 875 | **¥0.0176432 / ¥0.41** |

各阶段模型请求均有成功用量回报。Qwen 缓存折扣不计入保守核算，最终账单未读取。冻结集用量分为入库 5,156、查询 816 输入 Token，重写、重排和 DeepSeek 为 0 次。 [Qwen 官方价格](https://help.aliyun.com/zh/model-studio/qwen-plus) · [Embedding 官方价格](https://help.aliyun.com/zh/model-studio/text-embedding-v4)

本机证据目录为 `backend/target/freeze-fixes/real-acceptance-20261201/`。主链含 `real-core-18130.json`、`business-reconciliation.json`、`receipt-mysql.tsv` 和 `provider-and-ui.log`，冻结集含 `metrics-real-all-holdout.json`、`rag-summary.json` 及供应商回执计数。两套临时项目均已停止，各保留五个独立卷，关停核对见 `shutdown-and-isolation.json`。两套 Milvus 停止时均返回退出码 134，退场后读回未纳入本次验收。18080 的后端构建标识、`CONTROLLED` 和 `TEST_128` 保持原样。

## 遗留事项与冻结

| 优先级 | 事项及影响 |
| --- | --- |
| P0 部署验证 | 公网 TLS 与生产账号留待获得对应部署授权后核验。 [受控升级边界](../deploy/CONTROLLED-UPGRADE.md) |
| P1 功能或质量 | Qwen4-Max 真实柱图与自然语言切表通过，完整经营概览、真实补货引用、更广泛的 Qwen 自主组合 MCP/RAG 和跨供应商降级尚无放行证据。DENSE 相关性过滤的独立盲测保留 11/12 Recall@5，仍漏一个同义样本。DENSE 和 FIXED 继续为默认。IAM 平台级账号、管理员角色与专项审计保留为功能边界。 |
| P2 运维与体验 | 保留 ECharts 包体积告警和 Milvus 单机退出异常记录。旧拓扑 `bizagent-knowledge` 的数据卷曾在非正常停机后出现 `etcdserver: leader changed`，发布栈使用独立数据卷。同源响应仍有重复的相同 `X-Content-Type-Options` 头。外层反向代理的空闲超时、真实服务器性能、异机备份和监控告警仍需独立验证。单节点方案的恢复依赖停机备份。 |

V1.0 功能范围冻结，付费模型专项结束。正式切换完成后进入维护和源码学习。 [已知限制与技术债务](../KNOWN-LIMITATIONS.md)

## 源码学习顺序

1. [经授权受理分析任务及工作线程](../../backend/bizagent-agent/src/main/java/com/bizagent/agent/service/AgentTasks.java) → `AgentConversationController` → `AgentTaskStream`。看请求幂等、每个事件前的授权与断流重放。
2. [创建一次 Harness 与工具白名单](../../backend/bizagent-agent/src/main/java/com/bizagent/agent/harness/BusinessHarness.java) → `RoutedModel` → Java 业务工具、`KnowledgeRetrieval` 与 `SupplierMcpClient` → `AgentResultDecoder`。
3. [知识 Outbox 与领取状态机](../../backend/bizagent-knowledge/src/main/java/com/bizagent/knowledge/service/KnowledgeIngestQueue.java) → `KnowledgeIngestWorker` → MinIO、页码切片、Milvus 与发布事务。
4. [补货草案、审批和执行](../../backend/bizagent-execution/src/main/java/com/bizagent/execution/service/ReplenishmentService.java) → IAM 锁定和事实复核 → 本地事务创建模拟订单与审计。
5. [Vue 白名单渲染](../../frontend/src/features/assistant/ui/SchemaRenderer.vue) → `useAssistantWorkspace` 的 SSE 与历史绑定 → 已验证的业务图表或降级展示。
