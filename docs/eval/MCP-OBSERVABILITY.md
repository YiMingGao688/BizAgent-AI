# MCP、多模型与外部 Trace 验收

## 实际运行

BizAgent 仍是七模块 Spring Boot 4.1.3 单体。供应商工具以独立 Java 进程运行，使用构件内的 Tomcat 与 MCP Java SDK 0.17.2。AgentScope Java 2.0.5 客户端使用 `McpClientBuilder.buildAsync()`、`initialize()`、`listTools()`、`callTool()` 和 `close()`。实际协商为 Streamable HTTP `2025-06-18`。发现清单只有 `querySupplierLeadTime`。无专用令牌返回 401，带浏览器 Origin 返回 403。实测连接关闭的 DELETE 返回 200。 [AgentScope 2.0.5 客户端](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.5/agentscope-core/src/main/java/io/agentscope/core/tool/mcp/McpClientBuilder.java) · [MCP Java SDK](https://github.com/modelcontextprotocol/java-sdk/tree/v0.17.2)

供应商进程只监听本机，启动脚本清空继承环境并单独注入 MCP 令牌。协议 Schema 约定 `sku`、`tenantId`、`shopId`。模型 Schema 仅包含 `sku`，其余范围来自当前 IAM。工具调度前后复核权限，应用忽略远端描述和自由文本，仅交付字段、范围、来源版本及数值单位都符合约定的结构化数据。MCP 参加本轮 8 次工具、45 秒任务时限，单次 RPC 默认 3 秒。普通工作台、RAG、审批和 RocketMQ 沿用原路径。

```mermaid
flowchart LR
    HTTP[用户提交任务] --> Harness[HarnessAgent 与模型路由]
    Harness --> Local[本地库存与销量工具]
    Harness --> RAG[当前授权知识引用]
    Harness --> Adapter[MCP 白名单与当前 IAM]
    Adapter --> Supplier[独立供应商 MCP]
    Local --> Verify[本轮证据与 Java 风险计算]
    RAG --> Verify
    Supplier --> Verify
    Verify --> SSE[已核验结果与 SSE]
    Harness --> Trace[ModelJournal]
    Adapter --> Trace
    Verify --> Trace
    SSE --> Trace
    MQ[RocketMQ 及入库任务] --> Trace
    Approval[审批和执行审计关联] --> Trace
    Trace --> Jaeger[OTLP 异步批量发送到 Jaeger]
```

## 联合问答与权限

- 在星河旗舰店，**可控模型**实际运行 `queryInventory`、`querySkuContribution`、`searchKnowledge` 和 `querySupplierLeadTime`。MySQL 库存 20 件、近七日支付 120 件，预计覆盖 1.17 天。《补货制度.pdf》版本 1 第 2 页验证 3 天预警线。独立 MCP 返回模拟交期 5 个自然日、每周能力 240 件。按近七日销量水平，Java 判断交付前存在预测性断货风险。没有创建草案或补货单。该轮提交至结果 1.194 秒。 [工作台实拍](../design/supplier-mcp-workspace.png)
- SSE 发布工具开始、完成及最终结果。刷新历史可读；同对话追问“它的交付周期和供货能力怎么样？”重新调用 MCP 并取得新证据引用。跨租户读任务 404，店铺错配 403。自动化覆盖未知工具、伪造范围、恶意返回文本、非整数回执、无库存权限及取消。
- 将 MCP 连接地址设为未监听的本机端口。联合问答仍交付库存和 PDF 引用，交期留空并提示证据不足。独立库存问答和知识问答成功。另将 OTLP 接收地址设为未监听端口，真实 RocketMQ 上传发布、库存问答和知识问答继续成功。

## 真实模型与成本

百炼使用经确认的华北 2 工作空间原生端点，读取进程注入的凭据。Qwen 最终按用户确认的两次请求复测明确指定库存工具的问法，实现单工具闭环。Qwen 仍可用 FIXED，AUTO 继续是实验功能。没有使用 DeepSeek、真实跨供应商降级或额外 Embedding 额度。 [百炼地区端点](https://help.aliyun.com/zh/model-studio/base-url) · [Qwen 原生 API](https://www.alibabacloud.com/help/en/model-studio/qwen-api-via-dashscope)

| 联调 | 实际结果 | 用量与估算 |
| --- | --- | --- |
| `qwen-plus` 首次 | 选中 `queryInventory` 后发生 `REJECTED_TOOL`。SDK 源码和离线复现确认流式参数续帧 `__fragment__` 可导致该拒绝，原始帧按脱敏约定未保存。应用现在仅让 DashScope 已授权调用的合法续帧进入 SDK 合并，完整实参仍核验。 | 1 次，输入 1,957、输出 20，估算 ¥0.0016056。 |
| `qwen-plus` 第一次复测 | 模型直接输出库存焦点且没有工具记录，结果解码以证据不足拒绝。 | 1 次，输入 1,954、输出 28，估算 ¥0.0016192。 |
| `qwen-plus` 最终复测 | 成功调用实际库存工具，校验后返回可售 20 件和 `inventory/stock` 布局。SSE 端到端 3.621 秒，供应商两次调用 975 和 1,820 毫秒。 | 2 次，输入 4,104、输出 81。一次回报缓存 1,216，另一次未报告。估算 ¥0.0034452。 |
| `text-embedding-v4` | 真实 RocketMQ 消费，MinIO 原件校验一致，发布两页 PDF 并在 Milvus 独立 1,024 维集合实查两个向量。受理后的客户端等待 4.817 秒，供应商耗时 831 毫秒。 | 1 次，输入 196，估算 ¥0.000098。 |

累计使用 Qwen 4 次，Embedding 1 次，未超逐次明确授权的额度。Qwen 三轮中仅最终一轮交付了可验证工具证据。样本仅覆盖单工具与库存卡，Qwen 自主联合检索、真实 MCP 选型、柱表切换和真实跨供应商降级继续待验证。Qwen 估算合计 ¥0.00667，金额按项目计价配置计算。

## 外部观测及评估回归

使用 Boot BOM 管理的 OpenTelemetry SDK 1.62.0，以 OTLP/HTTP 批量导出到独立 Jaeger 2.16.0。沿用 MySQL 已提交的 Trace 元数据。同一业务 UUID 映射成 W3C Trace ID，异步分析、MQ 与 SSE 重连使用相同根标识。导出记录固定阶段、状态、耗时与已报告 Token，排除密钥、认证头、租户标识、聊天正文及完整文档。队列有上限、导出超时，外部后端故障不阻塞业务。Jaeger 本机测试使用内存存储。 [OTel Java SDK](https://opentelemetry.io/docs/languages/java/sdk/) · [Jaeger 单容器](https://www.jaegertracing.io/docs/2.16/getting-started/)

- 联合问答从 Jaeger 实查 19 个 spans，外部工具、模型、检索、证据、UI 绑定和 SSE 指向同一根。真实 Embedding 入库 Trace 有 8 个 spans，包含 MQ 生产与消费并共享根。在隔离审批用例中，同一 Trace 有 23 个 spans，包含 `APPROVAL`、`EXECUTION`。 [Jaeger 实际截图](../design/supplier-mcp-jaeger.png)
- Maven `verify` 123 项成功，含原 115 项与 8 项新增用例，失败和跳过均为零。收紧回执类型及工具注解校验后，51 项 Harness 与 MCP 定向测试再次通过。前端生产构建成功，浏览器实际登录并收到了 MCP SSE。以未监听的 OTLP 地址单独重跑审批幂等用例，应用发生实际导出错误，审批与一次执行仍通过。日志为 `verify.log`、`mcp-final-tests.log`、`frontend-build.log` 和 `approval-observer-outage.log`。
- 在第十一轮原 Milvus 集合及对应 MySQL 快照上复跑 57 × 5 个检索。五策略的 Recall@5、MRR@5 和负样本空结果完全复现。DENSE 仍为 7/7，四个含 BM25 的策略为 3/7。退役 PDF、跨租户知识库及普通运营调试继续返回 404、404、403。该对照排除了代码更新导致该差异的证据，跨集合差异的具体得分归因仍需单独比较。
- 原始脱敏证据在 `backend/target/round12-verification/`。主要文件有 `supplier-protocol.json`、`joint-controlled.json`、`joint-outage.json`、`observer-outage.json`、`qwen-explicit.json`、`embedding-live.json`、`supplier-usage-final.txt` 和 `snapshot-comparison.json`。该目录由 Git 忽略。

## 本机复现

用隔离数据库、MinIO 桶和 Milvus 数据库。项目根目录运行以下 PowerShell，先完成 Maven 后端打包和前端生产构建。MCP 进程和同一启动会话的应用使用相同专用令牌。

```powershell
$env:BIZAGENT_MCP_SUPPLIER_TOKEN = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
.\scripts\start-supplier-mcp.ps1
docker compose -f .\deploy\observability\compose.yaml up -d
$env:BIZAGENT_MCP_SUPPLIER_ENDPOINT = 'http://127.0.0.1:18787/mcp'
$env:BIZAGENT_TRACE_OTLP_ENDPOINT = 'http://127.0.0.1:24318/v1/traces'
.\scripts\start-local-dev.ps1 -Mode controlled -KnowledgeQueue rocketmq -BackendPort 8087 -FrontendPort 4187 -Preview
node .\scripts\verify-supplier-mcp.mjs http://127.0.0.1:4187 controlled
```

HTTP 复现脚本读取 `BIZAGENT_EVAL_PASSWORD` 并通过真实 Session 和 CSRF 发起请求。联合场景初始化需使用尚未登记模拟补货制度的隔离库。正式联调可用 `-Mode real -ChatProvider qwen -QwenRegion cn-beijing -EmbeddingMode test -QwenBudget <当次授权额度>`。`BIZAGENT_AI_MODELS_QWEN_WORKSPACE` 单独设置同区域的已授权工作空间。真实 Embedding 可独立启用 `-EmbeddingMode qwen -EmbeddingBudget <当次授权额度>`。
