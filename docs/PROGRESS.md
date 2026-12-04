# BizAgent AI 项目进度

**记录日期** 2026-12-03

## 2026-12-03 最终收尾更新

V1.0 功能开发和付费专项结束。受控候选 `v1.0.0-rc20261203` 已通过 176 项 Maven 回归、Docker/Nginx/SSE、历史数据恢复、原会话投影及可控业务演示。2026-12-04 已在 18080 完成 `v1.0.0-rc20261203` 切换、五卷冷备恢复及零付费冒烟。正式发布后进入维护与源码学习。 [受控发布与回归](deploy/FINAL-RC.md) · [升级与回滚](deploy/CONTROLLED-UPGRADE.md)

最新流式协议修复和 196 项回归已独立归档。独立补丁版 Qwen4-Max 完成真实概览三工具调用，最终答复触发 `RESULT_FIELDS` 后按条件停止，补货引用未执行。真实柱图、显式展示与同会话自然语言切表的通过证据保留。 [真实验收](eval/QWEN4-EXPERIMENT.md)

| 阶段 | 状态 | 当前证据 |
| --- | --- | --- |
| 产品需求与设计 | 外部复审通过 | [PRD v1.0](01-PRD.md) · [设计规范](design/DESIGN-SYSTEM.md) |
| 系统架构与技术计划 | 外部架构评审通过 | [系统架构](02-ARCHITECTURE.md) · [技术版本矩阵](03-TECH-STACK.md) · [决策记录](DECISIONS.md) |
| 独立前置 POC | 已结束，成果继续保留 | POC-01 外部评审通过，15 项 PASS，8 个 JUnit 通过。POC-02 可控模型 39 个用例通过，真实 Qwen 随 AI 功能迭代验证。 [POC-01](poc/POC-01-REPORT.md) · [POC-02](poc/POC-02-REPORT.md) |
| MVP 0.1 正式工程首轮 | 初始化与首页联调已通过报告层面评审 | [后端父 POM](../backend/pom.xml) · [前端工作台](../frontend/src/features/dashboard/DashboardView.vue) · [依赖锁](../frontend/package-lock.json) |
| MVP 0.1 正式工程第二轮 | 数据库、登录、基础 RBAC 与租户店铺隔离已通过报告层面验收 | [ER 图](design/iam-schema.md) · [登录截图](design/login-local.png) |
| MVP 0.1 正式工程第三轮 | 已通过报告层面验收 | [台账 ER 图与接口](design/business-schema.md) · [工作台实拍](design/ui-dashboard.png) |
| MVP 0.2 正式工程第四轮 | 可控模型已通过报告层面验收，DeepSeek 真实库存问答已实测通过，Qwen 受百炼账户状态阻塞 | [可控库存问答](design/ui-assistant-inventory.png) · [DeepSeek 实际页面](design/ui-assistant-deepseek.png) |
| MVP 0.2 正式工程第五轮 | 多轮对话、持久化和 SSE 已通过报告层面验收 | [桌面三轮问答](design/ui-assistant-workspace.png) · [移动端](design/ui-assistant-workspace-mobile.png) |
| MVP 0.2 正式工程第六轮 | Agentic RAG 基础工程已通过报告层面验收 | [知识中心](design/ui-knowledge-library.png) · [Agentic RAG](design/ui-assistant-rag.png) |
| MVP 0.2 正式工程第七轮 | 只读 Generative UI 已完成可控模型与浏览器验证。真实语义召回及 DeepSeek 联合问答已实测 | [UI 协议](design/assistant-ui.schema.json) · [运行样例](design/assistant-ui-example.json) · [真实联合问答](design/ui-genui-real-rag.png) |
| MVP 1.0 正式工程第八轮 | 人工审批、模拟补货、安全执行和恢复已通过报告层面验收 | [执行服务](../backend/bizagent-execution/src/main/java/com/bizagent/execution/service/ReplenishmentService.java) · [数据库迁移](../backend/bizagent-bootstrap/src/main/resources/db/migration/V8__replenishment_execution.sql) |
| P1 正式工程第九轮 | 进阶检索、检索调试和离线冻结集已验证，真实模型 8 条样本已实测 | [数据集和评估](eval/README.md) · [检索调试截图](design/rag-retrieval-debug.png) |
| P1 正式工程第十轮 | 模型治理、追踪及本机对照已通过报告层面验收 | [冻结对照及复现](eval/MODEL-ROUTING.md) · [治理页面](design/model-governance.png) |
| P1 正式工程第十一轮 | RocketMQ 异步知识入库与任务可靠性已通过报告层面验收 | [复现与运行证据](eval/KNOWLEDGE-MQ.md) · [知识中心](design/knowledge-mq-ingestion.png) |
| P1 正式工程第十二轮 | 只读 MCP、真实 Qwen 单工具、真实异步 Embedding 和外部 Trace 已通过报告层面验收 | [联调记录](eval/MCP-OBSERVABILITY.md) · [Jaeger](design/supplier-mcp-jaeger.png) |
| 正式工程第十三轮 | 已完成本机容器部署、IAM 缺口修复、可控场景及隔离恢复验证，V1.0 功能范围冻结 | [验收与遗留](eval/FINAL-ACCEPTANCE.md) · [部署指南](deploy/DEPLOYMENT.md) |
| V1.0 发布后修复 | 修复已提交，隔离回归与默认 GitHub Actions 通过。本机发布标识 `v1.0.0-r13fix` | [交接](HANDOVER.md) · [发布后复验](eval/FINAL-ACCEPTANCE.md#发布后修复复验2026-12-01) · [CI 运行](https://github.com/YiMingGao688/BizAgent-AI/actions/runs/46567569888) |

## 首轮交付

- Java 21 与 Spring Boot 4.1.3 单应用装配七个 Maven 模块。工程从 `bizagent-bootstrap` 启动，当前运行依赖启用 MVC、Spring Security 7.1.3 与 Jackson。MyBatis-Plus 3.5.18、MySQL 8.4.13 及 Flyway 12.4.0 已在父 POM 固定为业务底座版本。
- 显式启用 `demo` 后，通过回环地址上的 `GET /api/dashboard` 返回固定模拟店铺快照。默认取基准日 2026-11-27 之前的七个完整自然日，也支持 30 天和本月。页面标记数据来源，显示相邻等长对照期。默认环境与生产 profile 组合限制见决策记录。
- 首页采用用户提供的简约风格。指标栏、分组柱图、分类横条、热销排行、搜索、常用功能、AI 助手、异常提醒与活动均已布局。AI 助手和未开发入口以规划状态呈现。 [参考图](design/homepage-reference.png) · [1440 × 1024 实测](design/homepage-demo-1440.png) · [1920 × 1080 实测](design/homepage-demo-1920.png)
- Vue 3、Vite、Pinia、Vue Router、Axios、ECharts、Tailwind、Lucide 与 shadcn-vue 组件已装配。依赖采用精确版本和 npm 锁文件。初始化了本地 Git `main` 分支，构建、缓存、临时数据库及配置凭据由忽略规则排除。

## 首轮验证

| 检查 | 结果 |
| --- | --- |
| Maven Reactor | `verify` 成功，6 个测试通过。覆盖指标对账、周期、无效参数、只读安全、默认 profile 与生产组合。核对七模块依赖和 JAR 内容 |
| Spring Boot 与 Vue | 8080 后端 demo 和 5173 Vite 已启动。经 Vite 代理读取来源为 `DEMO` 的同源 JSON |
| 前端依赖和构建 | Node 24.15.0、npm 11.12.1。独立目录 `npm ci` 成功，类型检查及生产构建通过 |
| Edge 浏览器 | 开发版和生产预览均完成 1440px、1920px 与 390px 冒烟。通过周期联动、侧栏折叠、分组收展、Ctrl+K / SKU 搜索、提醒定位和用户菜单。应用控制台错误与资源加载失败均为 0 |

生产预览曾发现 ECharts 分组后的循环导入。将 ECharts 和 ZRender 放入同一构建块后，重新验证生产 JS、图表渲染和联调通过。Lucide Vue 的锁定版本可运行，原包发布记录已标记弃用。

## 第二轮交付与验证

- `local` 通过 MySQL 8.4.13、HikariCP 7.0.2、MyBatis-Plus 3.5.18、Flyway 12.4.0 接入隔离的 `bizagent_local`。Flyway 从空库成功应用 V1 结构和 V2 模拟资料迁移，共 8 张 IAM 与店铺表。账号口令从 Git 忽略的配置注入并用 BCrypt 散列。 [ER 图与字段说明](design/iam-schema.md)
- 登录、退出、当前用户、租户和店铺筛选使用 Spring Security 同源 Session 与 CSRF。每次读取复核数据库的账号状态、角色与范围。当前店铺通过服务端 Session 选定，前端请求携带的范围只用于一致性比对。另一标签页切换后，旧范围查询会返回 403 并清空旧结果。
- 保留原工作台以及模拟数据标记。新增简约登录页、字段校验、路由守卫、当前账号与范围切换。401 返回登录页，403 显示无权限状态。 [本轮登录页实拍](design/login-local.png)
- Maven 七模块 `verify` 实际通过 17 个测试，其中 11 个连接隔离的 `bizagent_iam_test`。覆盖正常与错误登录、CSRF、Session ID 轮换、跨租户、跨店铺、角色不足、退出、禁用账号、店铺撤权及复合外键。 [IAM 集成测试](../backend/bizagent-bootstrap/src/test/java/com/bizagent/bootstrap/LocalIamIntegrationTest.java)
- `npm run build` 通过，开发版与生产预览均在 Edge 实测登录、范围切换、401/403、退出及首页图表和周期切换。应用 JS 异常及非预期资源加载失败为 0。匿名 demo 的首页、两张图表、周期切换和侧栏折叠回归通过。

## 第三轮交付与验证

- V3 新增七张台账和覆盖表，V4 为本地两个租户、四个店铺生成 30 天模拟数据，共 32 个 SPU、64 个 SKU、4,522 笔订单、5,152 条订单行。隔离测试库和本地开发库均迁移至 V4，V1、V2 校验值未变。 [结构、口径和 EXPLAIN](design/business-schema.md)
- 商品、订单、库存支持只读搜索、筛选、分页和详情。运营人员、运营主管和客服按各自范围读取，客服只获得订单基础状态。租户管理员单独持有该角色时无经营权限。 [商品](design/business-products-local.png) · [订单](design/business-orders-local.png) · [库存](design/business-inventory-local.png)
- `local` 工作台从与台账共用的 MySQL 事实读取聚合和库存风险。固定七天样例独立复算得到 840 对 1,000 件（−16%），SKU-A 下降 120 件、覆盖 1.17 天。实际零值、零基期和缺失日期分别处理。匿名 `demo` 仍使用原有静态数据。 [工作台](design/business-dashboard-local.png) · [只读 Java 查询接口](../backend/bizagent-business/src/main/java/com/bizagent/business/api/query/BusinessQueries.java)
- Maven 22 项测试通过，含真实 MySQL 迁移、独立对账、角色权限、跨租户与跨店铺、旧 Session 失效以及 demo 回归。前端生产构建通过。Edge 开发版实测三个台账、首页周期与图表、店铺切换、客服字段和跨标签页错配。 [集成测试](../backend/bizagent-bootstrap/src/test/java/com/bizagent/bootstrap/LocalIamIntegrationTest.java)
- **IAM-01 尚未完整交付**。目前支持账号状态检查、预置角色和店铺授权的读取及校验。仍缺租户管理员的本租户账号列表、账号启停操作，以及预置角色和店铺授权的授予与收回操作。
- 本机复核在临时库实际重放 V2 到 V4，四个版本的校验和与开发库一致。Flyway 在已到 V4 的开发库重复执行为零项迁移。独立 SQL 与接口对齐两期合计、逐日金额、分类构成、SKU 排行及库存风险。Maven `verify` 通过 22 项。8 条实际 Mapper 查询的单次根节点耗时为 0.110–2.320 ms。同源工作台接口在 5 个并发会话、50 次请求下的 P95 为 60.2 ms。本机证据位于 `backend/target/round3-acceptance`。

### 第三轮 UI 可读性调整

- 重做登录、侧栏工具栏、工作台和商品、订单、库存台账的排版。数据口径及 Session、租户和店铺权限沿用第三轮实现。 [登录](design/ui-login.png) · [工作台 1440px](design/ui-dashboard.png) · [工作台 1920px](design/ui-dashboard-wide.png) · [工作台 390px](design/ui-dashboard-mobile.png) · [商品](design/ui-products.png) · [订单](design/ui-orders.png) · [库存](design/ui-inventory.png)
- `npm run build` 通过。Edge 生产预览完成本地七组业务回归，另实测 320、390、768、1024、1440 和 1920px 工作台宽度、移动导航与详情焦点恢复、Ctrl+K 搜索及趋势金额表。应用控制台错误与非预期资源加载失败均为 0。匿名 demo 的两张图表、周期和侧栏交互通过。ECharts 构建块约 181 kB gzip，Vite 仍提示单块压缩前超过 500 kB。

## 第四轮交付与验证

- 正式接入 AgentScope Harness、Core 和 DashScope 适配器 2.0.5。可控模型经真实 Harness 调用四项只读业务工具，HTTP 单轮结果由服务端按本轮证据构造。统计使用基准日 2026-11-27，库存标注独立快照。 [运行入口](http://127.0.0.1:5173/ai) · [业务工具](../backend/bizagent-agent/src/main/java/com/bizagent/agent/harness/BusinessTool.java)
- Maven `verify` 通过 53 项，含 19 项真实 MySQL 与 HTTP 集成测试。Edge 新问答及原工作台、台账回归通过。模型不可用时实测问答返回 503，固定工作台仍返回 840 件。测试日志、运行依赖和本机问答记录位于 `backend/target/round4-verification`。
- `local` 默认使用标明「可控模型」的固定问法适配。真实 `qwen-plus` 已确认北京地域和原生端点。获准的两次请求中，首个库存推理请求收到百炼 HTTP 400 `Arrearage`，前端显示服务暂不可用。工具执行 0 次，供应商未返回 Token，浏览器 HTTP 耗时 1,876 ms。证据位于 `backend/target/round4-verification/qwen-live-summary.json`。 [百炼错误码](https://help.aliyun.com/zh/model-studio/error-code#overdue-payment) · [实际页面](design/ui-assistant-qwen-error.png)
- 百炼联调在确认有效凭据及请求额度后，可用 `DASHSCOPE_API_KEY` 和本机启动参数 `--bizagent.ai.mode=dashscope`、`--bizagent.ai.region=cn-beijing`、`--bizagent.ai.model-id=qwen-plus`、`--bizagent.ai.provider-request-limit=2` 启动。进程额度耗尽后问答入口返回不可用。 [百炼地域与原生 API 地址](https://help.aliyun.com/zh/model-studio/base-url)
- 2026-11-28 使用 AgentScope OpenAI 兼容扩展 2.0.5 对接 DeepSeek 官方 `/chat/completions`。`deepseek-flash` 在获准的两次推理内选择 `queryInventory({"sku":"SKU-A"})`，返回的工具证据通过校验。星河旗舰店的 MySQL 模拟事实为可售 20 件、近七日支付销量 120 件、预计覆盖 1.17 天。本轮用量为输入 1,854、输出 76 Token，浏览器接口耗时 2,771 ms。54 项后端测试及前端生产构建通过。回执及工具证据在 `backend/target/round4-verification/deepseek-live-summary.json`。 [实际页面](design/ui-assistant-deepseek.png)
- DeepSeek 本地联调采用进程环境变量 `DEEPSEEK_API_KEY`，并显式设置 `--bizagent.ai.mode=deepseek`、`--bizagent.ai.model-id=deepseek-flash` 和获准次数对应的 `--bizagent.ai.provider-request-limit`。常用本机入口默认使用可控模型。 [DeepSeek Tool Calling](https://api-docs.deepseek.com/guides/tool_calls/)

## 第五轮交付与验证

- Flyway V5 在本机项目库及测试库创建 `agent_conversation`、`agent_task` 和 `agent_message`。会话可新建、切换、重命名与删除，页面刷新后读取原会话和任务。 [V5 迁移](../backend/bizagent-bootstrap/src/main/resources/db/migration/V5__agent_conversations.sql) · [会话与任务接口](../backend/bizagent-agent/src/main/java/com/bizagent/agent/web/AgentConversationController.java)
- 可控模型经真实 Harness 和 MySQL 完成星河旗舰店三轮问答。以 2026-11-27 为分析基准日，SKU-A 可售 20 件、预计覆盖 1.17 天，七日销量从 240 件降到 120 件。两个追问由已核验 SKU 解析指代，各自重新调用授权工具。
- SSE 实测事件顺序为 `accepted → running → tool_started → tool_completed → result → completed`。浏览器中途断开后通过原任务状态恢复，三轮共三项提交。实际 MySQL 与 HTTP 测试覆盖同时重发、取消、超时、模型不可用、跨用户及跨店、撤权后历史隔离和已连接流关闭。全套 61 项后端测试及前端生产构建通过。
- 经本机 Vite 代理测量，5 并发会话、50 次可控模型问答的首个受理事件 P95 为 142 ms，终态和状态回读 P95 为 437 ms。Edge 验证 1440、390 和 320px 的消息滚动与输入框位置。本机后端重启后重新登录，仍能恢复已完成的三轮会话。证据位于 `backend/target/round5-verification`。 [桌面实拍](design/ui-assistant-workspace.png) · [移动实拍](design/ui-assistant-workspace-mobile.png)

## 第六轮交付与验证

- V6 新增知识库、文档、版本、切片、入库任务，V7 为模拟账号授予知识权限。两租户各五份 PDF 已实际入库，20 个物理页映射到 20 个切片。原件从 MinIO 下载后逐份对比 SHA-256。Apache Tika 4.2.0 使用页容器定位，另以 PDFBox 3.0.8 核对物理页数。 [模拟样本](knowledge-samples/) · [原件与索引 Compose](../deploy/knowledge/compose.yaml)
- 本机使用 Milvus 2.6.27、Java SDK 2.6.28、MinIO Java SDK 9.0.4 和独立测试向量集合。可控模型通过四个授权工具得到星河旗舰店 SKU-A 可售 20 件、近七日销量 120 件、覆盖约 1.17 天。两租户的补货制度引用均定位到版本 1 第 2 页。Java 以模拟制度的 3 天预警线和 7 天目标计算出样本建议量 100 件。 [入库详情](design/ui-knowledge-document.png) · [联合问答](design/ui-assistant-rag.png)
- 实测同名文档跨租户隔离、运营角色拒绝管理、文档替换和删除、无效版本重试，以及知识权限切换后历史、Memory、SSE 重放与原件拒绝。文档中的防护反例可作为原文引用查看，其中的指令与伪造数字无法成为工具授权或业务结论。
- 实际暂停本项目 Milvus 时工作台和纯经营问答均能查询 840 件。联合问答保留库存证据并暂停给出补货量。故障版本在服务恢复后以同一版本 ID 重试成功并可检索。Maven `verify` 共 66 项通过，前端生产构建通过。
- 本地证据保存在 `backend/target/round6-verification`。真实百炼嵌入仍需确认地域、工作空间和新额度。第六轮未消耗真实模型请求。

## 第七轮交付与验证

- AI 答复支持文本、KPI、柱状图、折线图、饼图、表格、库存、制度引用和补货建议。Java 从当轮选中的证据绑定布局，SSE 与会话历史交付同一份核验结果。Edge 实测展示切换会重查事实，刷新可恢复布局，断线可读取原任务。 [经营概览](design/ui-genui-overview.png) · [柱状图](design/ui-genui-comparison.png) · [表格追问](design/ui-genui-table.png) · [库存](design/ui-genui-inventory.png) · [补货建议](design/ui-genui-advice.png) · [移动端](design/ui-genui-mobile.png)
- 获准在华北 2（北京）工作空间调用 `text-embedding-v4`，实际返回 1024 维向量。两个租户共 10 份模拟 PDF、20 个切片入库。原问法和同义问法的首条引用均为《补货制度》版本 1 第 2 页，无关问题返回空结果，跨租户检索和引用读取均返回 404。 [百炼模型说明](https://help.aliyun.com/zh/model-studio/text-embedding-v4)
- 真实 `deepseek-flash` 自主调用库存、经营统计、SKU 销量贡献和制度检索。可信事实为 SKU-A 可售 20 件、七日支付销量 120 件、覆盖约 1.17 天。根据预警线 3 天及目标覆盖 7 天计算的只读建议为 100 件。该联合问答使用固定证据视图交付，浏览器成功打开所引 PDF 的第 2 页。 [真实联合问答](design/ui-genui-real-rag.png) · [DeepSeek Tool Calling](https://api-docs.deepseek.com/guides/tool_calls/)
- Maven `verify` 实际通过 80 项，前端生产构建通过。覆盖布局上限、未知组件、恶意字段、越权证据、缺失数据、SSE 重连和历史恢复。隔离测试库收回知识权限后，真实联合问答历史为空，原任务、SSE 回放与 PDF 返回 403。权限恢复后读回成功。
- 本轮百炼调用 16 次，DeepSeek 调用 7 次。真实布局试验中柱状图答复安全降级，改表格追问因无效证据引用被拒。简化后的绑定已通过自动化和可控模型浏览器测试。真实模型对同一数据的展示切换待补充额度后复测。
- 脱敏证据位于 `backend/target/round7-verification`，包括可控模型的浏览器记录、真实召回记录、模型回执及真实任务的 SSE 转储。

### 补货诊断修复

- 旧 8080 实例运行第五轮 JAR。事故请求以可控模式结束为 `UNSUPPORTED`，当轮工具调用为零，允许工具列表缺少知识检索。第七轮修复前的实例已能检索制度，但将同一问题路由至单独的制度查询。
- Vite 开发和预览统一使用可配置的后端地址。本机联调指向 8083。可控模式组合已有的制度和 SKU 库存条件，HarnessAgent 明确区分只读库存诊断和实际写操作。制度、库存及销量仍由授权工具提供，Java 按核验证据计算建议量。
- 可控模式在 5173 实测原句及两种改写均调用库存、经营统计、SKU 销量贡献和知识检索，并返回建议量 100 件及《补货制度》第 2 页。单独问制度和库存只调用对应工具，明确下单请求调用工具为零。4183 浏览器验证原句的库存、建议、引用和四项 SSE 工具事件。该次 Maven 81 项通过，前端生产构建通过。验证证据位于 `backend/target/replenishment-fix`。
- 获准后，`deepseek-flash` 的首次请求已完成四项工具调用，在最终证据集合校验时被拒。绑定调整后，原句、柱状图改写和表格追问均实测得到同一库存、销量、制度证据及 100 件建议。真实柱状图布局触发固定视图，表格成功由模型选择并通过校验。两轮销量数据一致，真实柱状图到表格的完整切换待复测。实际配额使用为 DeepSeek 8 / 8 次、北京百炼 `text-embedding-v4` 4 / 5 次。 该轮本机临时产物见原隔离验收记录。

## 第八轮交付

- 从通过证据校验的补货分析生成预览。运营人员确认后进入待审批，同店独立主管批准后由 Java 复核权限、政策、库存、销量和在途状态。审批冻结参数及版本。模拟补货单、执行成功状态和审计记录同事务提交，库存不随建单改变。
- V8 新建业务政策、草案、提交键、审批执行审计、模拟补货单五张表。V9 为本地模拟运营与主管配置批准分工。首次提交在知识原件或索引不可用时暂停，既有草案按独立业务政策继续复核。
- 本地服务接口包括 `GET /api/runtime` 及 `/api/execution/replenishments` 下的列表、预览 `POST /previews`、详情 `GET /{id}`、确认 `POST /{id}/submit`、决策 `POST /{id}/decision`、核对与授权重试 `POST /{id}/recover`。回执和审计随草案详情返回。跨店或跨租户只看到当前授权范围。
- Maven `verify` 实际通过 87 项，Vue 类型检查和生产构建通过。测试覆盖越权、并发去重、回滚、原结果待核对、一次授权重试、过期和政策失效。Edge 复用已保存的真实 DeepSeek 问答，运营发起并由主管批准，全程没有新模型调用。隔离 MySQL 对账确认待到货单一张、数量 100、可售库存 20、有效提交一条、审计四条。 该轮本机临时产物见原隔离验收记录。
- 本地 5173/8083 及独立预览 4184/8084 均核对到新构建。浏览器连到旧实例时在登录前阻断，未发送登录请求。测试库和本地开发库均执行 V8、V9。本地运行实例使用明确标记的可控模式和测试向量，已保存的真实答复依旧标明真实模型。 该轮本机临时产物见原隔离验收记录。

## 第九轮进阶检索

- 本机 Milvus 2.6.27 与 Java SDK 2.6.28 实测 Jieba 分词、BM25 索引和检索。全文与稠密向量使用独立集合，两路按当前范围及发布版本召回，RRF 合并稳定切片 ID。V10 增加已索引标识，管理员可回填既有版本。调试接口及排名仅限知识管理权限。 [Milvus 全文检索](https://blog.milvus.io/docs/v2.6.x/full-text-search.md)
- 57 条冻结问题全部跑过本机对照。测试和真实模式分别向两个租户合计导入 23 个三页版本，每种模式有 22 个生效版本和 1 个退役版本。真实 `text-embedding-v4` 在 8 条获准样本完成对照，`qwen3-rerank` 将到货核对从第 3 页移到正确第 2 页。DeepSeek 改写补全了优惠券追问。完整真实正样本的 Recall@5 仍待扩大验证，服务默认继续使用 DENSE。 [评估结果及成本口径](eval/README.md)
- 同一补货对话中的 `bar/skuUnits` 和 `table/skuUnits` 均通过真实模型及 Schema 校验。两轮工具独立取数，均返回 SKU-A 本期 120 件、对照期 240 件。浏览器从历史恢复柱图和表格时没有发起新分析任务。保留证据与白名单校验，新增节点位置和拒绝原因诊断。历史失败节点的原始 JSON 无留存。 该轮本机临时产物见原隔离验收记录。
- Maven `verify` 93 项通过，前端生产构建通过。实测跨租户知识库返回 404、退役 PDF 返回 404、普通运营调试返回 403。评估库新增模拟单为零，第八轮原模拟回执仍唯一保留。

## 第十轮模型治理

- 模型目录支持 DeepSeek、Qwen 及隔离的本地测试模型，租户启用 FIXED、实验 AUTO 或授权 MANUAL。白名单、证据验证和审批事务均沿用已有实现。经一次安全切换后显示实际模型，预算不足、未核验输出和授权变化有明确终态。
- V11、V12 增加调用台账、三级预算、租户策略及治理授权。同一 Trace ID 关联异步任务、检索、模型、工具、证据、布局、SSE 和后续审批与执行。管理页分开显示供应商和本地测试调用，展示路由候选、费用估算和时间线。 [实际页面](design/model-governance.png) · [时间线](design/model-governance-trace.png)
- 浏览器实测管理员保存 MANUAL、主管选择高档测试模型得到 SKU-A 20 件、结束后恢复 FIXED。第九轮真实 DeepSeek 柱图和表格成功从历史重放，期间未重新调用模型。 该轮本机临时产物见原隔离验收记录。
- Maven 全部 111 项通过，其中第九轮 93 项继续通过。前端生产构建通过，RAG 冻结集五种策略共 285 次已回归，默认仍为 DENSE。对照试验保留两项失败，评估库未新增模拟补货单。本轮未发起付费模型请求。 [评估记录](eval/MODEL-ROUTING.md)

## 第十一轮异步知识入库

- V13 用 Transactional Outbox 恢复待发任务。RocketMQ 5.5.0 与 Java SDK 5.2.1 仅用于 PDF 入库，消息只携带事件编号。发布和失败状态由 MySQL 持久化，消费者受单并发、授权复核、租约和付费核对限制。知识中心显示真实进度、失败原因、Trace 和可用的重试操作。
- 在隔离 MySQL、MinIO、Milvus 和真实 Broker 完成单份与 10 份批量测试。Broker 恢复后自动补发 8 份积压，消费者崩溃后从原任务续跑，Milvus 停机后向量故障按策略重试。验证采用可控向量，本轮真实 Embedding 和 Qwen 调用为零。 [实测和证据](eval/KNOWLEDGE-MQ.md)
- Maven `verify` 115 项全部通过，新加入 4 项真实 MQ 集成测试，覆盖重复消息、换版退役、授权变化、重试、死信和付费未知保护。前端生产构建通过。285 次冻结检索回归中，DENSE 指标与第十轮一致，BM25 负样本表现的差异已记录。 [运行记录](eval/KNOWLEDGE-MQ.md)

## 第十二轮 MCP、真实模型和外部追踪

- 独立本机 MCP Server 实测 Streamable HTTP `2025-06-18`。仅登记只读供应商交期工具，按当前租户和店铺校验模拟数据。可控模型联合库存、销量、企业制度和供货证据，实际交付 SSE 和已核验断货风险。连接失败时交期证据留空，库存和知识服务仍可用。
- 华北 2 `qwen-plus` 最终两次请求成功绑定 SKU-A 20 件及库存卡。保留前两次未交付记录。累计 Qwen 4 次、Embedding 1 次满足本轮额度。真实向量从 RocketMQ 入库后发布两页 PDF，Milvus 中核实两个 1,024 维向量。
- OpenTelemetry OTLP 导出至独立 Jaeger。核实同根的 MCP 联合、真实入库、审批与执行跨度。Maven `verify` 123 项通过，前端生产构建通过。使用第十一轮同一集合复测 285 次检索，复现 DENSE 及 BM25 指标。 [联调记录](eval/MCP-OBSERVABILITY.md)

## 发布后修复与复验

- 相对首发提交 `812d5a1`，修复提交补齐 `IamAuthority` 与 SSE 交付的并发授权、V15 付费向量批次恢复与人工核对、历史分页、数据库在途资格查询，以及 `jdeps` 架构边界测试。交接核对基线为 `5764abb`，提交索引见 [交接文档](HANDOVER.md#3-本次任务完成了什么)。
- 后端 `mvn verify` 在隔离回归库 `bizagent_rag_regression` 通过 124 项；启用 `BIZAGENT_MQ_TEST=true` 后，`KnowledgeRocketMqIntegrationTest` 在真实 Broker、MinIO 与 Milvus 上实际执行 6 项并全部通过，合计 130 项。`LocalIamIntegrationTest` 40 项含新增的交付期撤权、历史游标、主问题与在途单断言；`ArchitectureBoundaryTest` 2 项以 `jdeps` 校验模块只引用 `api` 包。
- 全新数据卷首次部署实测 82 秒就绪。发现并修复 `mq-topics` 初始化竞态：`mqadmin` 失败同样返回 0，且端口可用不代表 Broker 已完成初始化，首次部署曾丢失 `BizAgentKnowledgeIngest` 主题。现以 Broker 注册和 NameServer 路由可见为完成条件并带重试。修复后重新从空卷部署，两个主题路由均可见，后端零次消费者等待。
- 冒烟、五条演示与性能复测全部通过：10 份 PDF 异步入库 12.9 秒；概览问答先返回店铺事实、选定 SKU 后建议 100 件、执行后追问转为 `PENDING_REPLENISHMENT`；并发批准的一次响应为 `APPROVED`、另一次为 `EXECUTED`，随后读回同一回执且审计只有 1 条 `EXECUTED`。工作台 P95 64 ms、受理 P95 114 ms、首事件 P95 162 ms、完整单工具问答 P95 807 ms。
- 发布实例升级至同一构建（标识 `v1.0.0-r13fix`），数据库随启动迁移至 V15。证据位于 `backend/target/round13-resume/`。
- 2026-12-01 实际读取本机发布入口，返回 `v1.0.0-r13fix`、`CONTROLLED`、`TEST_128` 与 RocketMQ。本次审查重跑 Maven 默认套件，84 项通过，40 项隔离 MySQL 与 6 项 MQ 按开关跳过。前端生产构建通过。GitHub `5764abb` 默认 `push` 流程的 Maven、前端、镜像及同源 MySQL 验证通过，完整基础设施可选步骤跳过。 [CI 运行](https://github.com/YiMingGao688/BizAgent-AI/actions/runs/46567569888)
- 本次代码审查的四项冻结期修复已在本机验证。SSE 背压回归、历史与提问并发测试、付费核对拒绝测试及独立真实模型 Compose 零额度启动均通过。 [冻结期实测](eval/FINAL-ACCEPTANCE.md#冻结期四项复验2026-12-01)

## V1.0 真实模型最终验收（2026-12-01）

- 华北 2 `qwen-plus` 按自然问题自主调用三项经营工具，两次请求完成七天总览，与隔离 MySQL 的两期汇总和 14 个日金额对账一致。确认 SKU-A 后检索生效政策第 2 页，获得 100 件建议。用户提交和主管并发审批后仅有一张模拟待到货单、一条执行审计，在途复查不再给出数量。
- 独立真实 DENSE 冻结评估跑完 57 条，Recall@5 96%，MRR@5 0.862，P95 350 ms，越权和退役版本交付为零。全部负样本空结果 4/7，无关空结果 2/4。Qwen 三轮结构化业务证据有效，动态布局在白名单校验处降级。这两项质量限制仍保留。
- 本轮实际出站 Qwen 6 次，主链 Embedding 3 次，冻结集 Embedding 80 次。按回传用量和公开原价核算 ¥0.0176432。两套临时实例及其卷与 18080 分离，执行后停止容器并保留数据和证据。 [实测记录](eval/FINAL-ACCEPTANCE.md#真实模型最终验收2026-12-01)

## 本地运行

V1.0 优先从完整 Compose 的统一入口 `http://127.0.0.1:18080` 访问，Jaeger 本机诊断端口 `28086`。轻量和完整配置、版本识别及主机环境说明见 [部署指南](deploy/DEPLOYMENT.md)。以下 Windows 原生开发命令用于独立调试实例，之前的各轮地址只对应当时的验收证据。

在项目根目录使用 PowerShell 7.4 或更高版本。使用已初始化的项目数据库与已安装的前端依赖构建调试版本。

```powershell
.\backend\scripts\start-local-mysql.ps1
mvn -f .\backend\pom.xml package
npm --prefix .\frontend run build
```

维护与源码学习使用独立库和可控模型。继续使用与当前 MySQL 目录配对的 MinIO 桶和 Milvus 数据库。

```powershell
.\scripts\start-local-dev.ps1 -Mode controlled
```

可加 `-Offline` 停用向量服务。前端默认监听 5173，后端默认监听 8083。用 `-Preview -FrontendPort 4183` 接已有生产构建。启动时直连与经代理分别核对构建版本、构建时间、端口和模型模式。 `-RoutingFixtures` 用于隔离库中的两档可控模型对照。历史真实调用参数及结果单列。 [真实验收](eval/QWEN4-EXPERIMENT.md)

启动器复用项目便携 MySQL 8.4，本机为 `127.0.0.1:33367`。应用可用忽略的本地配置或注入 `BIZAGENT_DB_URL`、`BIZAGENT_DB_USER`、`BIZAGENT_DB_PASSWORD` 与可选的 `BIZAGENT_SEED_PASSWORD`。本地模拟登录信息和数据库测试凭据由既有本机配置管理。数据库回归只允许代码列出的隔离测试库。

使用 `./scripts/start-knowledge-mq.ps1` 启动单机 NameServer 和 Broker/Proxy，启动应用时加 `-KnowledgeQueue rocketmq`。默认检索 DENSE、模型 FIXED。旧拓扑的独立数据库、对象桶和 Milvus 数据库详见 [复现说明](eval/KNOWLEDGE-MQ.md)。

同一 MQ 消费组只运行一个对应数据库的应用实例。第十二轮的模型、MCP 和外部 Trace 历史复现配置见 [联调记录](eval/MCP-OBSERVABILITY.md)。

手动启动 Vite 时，开发和预览仍可通过 `BIZAGENT_API_PROXY_TARGET` 指定同一个后端。独立 `demo` profile 保留匿名首页，可独立于 MySQL 运行。MinIO 与 Milvus 沿用本机 Compose 启动方式。样本文档可用 `node scripts/generate-knowledge-samples.mjs` 生成。

## 功能冻结与后续入口

功能开发已结束。受控版正式放行并完成切换后，项目进入维护与源码学习。历史验收、研究记录和维护范围以版本清单与已知限制为准。 [验收汇总](eval/FINAL-ACCEPTANCE.md) · [已知限制](KNOWN-LIMITATIONS.md) · [源码学习入口](HANDOVER.md#5-推荐源码阅读顺序)
