# B 方案业务答复协议与真实检索盲测

真实盲测于 2026-12-01 完成，协议离线回归于 2026-12-02 完成。修改限定在独立 B Worktree。历史真实经营概览继续作为原 B 方案证据。

## 业务焦点与布局

柱图轮的两次 Qwen 请求均成功，`querySalesStatistics` 完成。Java 在绑定 UI 前拒绝了顶层 `focus`，原因是 `UNKNOWN_FOCUS`。旧日志没有保留具体值。本次用受控的非法枚举复现拒绝，原始真实输出的非法值仍未知。 [前次验收与真实截图](UI-B-REAL-ACCEPTANCE.md)

| 问题 | 结论 |
| --- | --- |
| `focus` 的必要性 | 它决定哪些证据足够、如何计算和组织业务回答、哪些上下文可供后续回合使用。金额与件数共用统计工具，库存量与覆盖天数共用库存工具。仅从工具名无法还原用户所问指标。澄清和拒绝写入也共用空证据。 |
| 冗余和生成负担 | 模型同时决定业务含义与组件，容易把比较、柱图或切表写进业务焦点。原提示和解码分别维护证据规则，也存在唯一证据应为空与可选证据须显式引用的歧义。 |
| 采用的最小方案 | 将已有的 14 个焦点和证据规则集中成隐式 V1 协议，从同一定义生成当前授权工具下的焦点说明和 Schema。布局继续是可选字段，沿用 B 版布局输入与现有浏览器交付协议。先核验业务及当前授权，再绑定布局。 |
| 拆成第二次生成的取舍 | 分开发请求会增加主体答复的请求次数和时延。当前在同一输出内分开验证，并保留证据合法时既有的一次布局修复。非法业务答复保持整轮拒绝。 |

诊断记录关联任务 ID、固定错误码、JSON 路径、业务 Schema 版本和候选布局版本。可辨识的通用协议词如 `COMPARISON` 可见，任意字符串、引文、密钥式内容及未知字段名不会写入日志。证据引用错误只记录数组位置。无法解析的 JSON 只记录根路径和错误分类。必需证据唯一时仍可由服务器绑定，多候选必须明确指定同轮引用。布局失败仍使用既有的受控修复或安全回退。 [协议定义](../../backend/bizagent-agent/src/main/java/com/bizagent/agent/harness/BusinessAnswerContract.java) · [证据与布局绑定](../../backend/bizagent-agent/src/main/java/com/bizagent/agent/harness/AgentResultDecoder.java)

## 结构化输出边界

| 机制 | 范围与本轮验证 |
| --- | --- |
| 现行提示词 | Harness 将同一目录中的枚举和证据规则交给模型选择。当前 Qwen 原生流式配置继续使用默认格式。Java 校验关注业务证据、数据范围和可交付布局。 |
| JSON Object | 百炼文档支持北京区 qwen-plus 非思考模式的 JSON Object。它只约束产生 JSON，无法保证 `focus` 命中枚举或证据关联正确。启用时请求提示必须包含 JSON 字样。真实供应商的流式工具组合待验证。 |
| JSON Schema | SDK 可构造带 `json_schema` 的原生请求，前提是服务端模型和参数组合支持。当前 qwen-plus 稳定别名未列入百炼严格 Schema 支持名单。这里生成的离线参考 Schema 含 `uniqueItems`，直接发给百炼严格模式也需要适配其支持的关键字。 |
| AgentScope 结构化调用 | v2.0.5 的结构化 `call` 可走原生格式或 `generate_response` 回退，文档规定回退可能产生额外恢复请求。现行 `prepareRun` 保持原白名单、零自动重试和预算边界。 |

用替身传输截获 AgentScope 2.0.5 生成的三种 DashScope 流式工具请求。默认模式省略 `parameters.response_format`，另外两种分别传入 `json_object` 与带 `strict: true` 的 `json_schema`。三种请求都保留工具和流式标记。此验证覆盖请求构造，厂商实测仍限于此前的默认模式。业务证据、当前权限与知识版本仍由 Java 应用复核。 [离线请求验证](../../local-data/acceptance/ui-b-answer-contract/verification.json) · [百炼模型信息](https://help.aliyun.com/zh/model-studio/qwen-plus) · [百炼原生 API](https://help.aliyun.com/zh/model-studio/qwen-api-via-dashscope) · [百炼结构化输出](https://help.aliyun.com/zh/model-studio/qwen-structured-output) · [AgentScope v2.0.5](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.5/docs/v2/en/docs/building-blocks/agent.md)

## 真实 RAG 独立盲测

在独立 MySQL 与 Milvus 副本验证锁定的 20 题。复核原集合的 69 条 1024 维向量摘要、22 个生效版本和 1 个退役版本。每题调用一次北京区 `text-embedding-v4`，从同一查询的授权稠密排名截取过滤前 Top5，并与在线相关性过滤后的引用比较。DENSE 保持默认。 [锁定盲测集](rag-b-blind.json) · [逐题结果、分数及账本](../../local-data/acceptance/rag-b-real-blind/results.json)

| 指标 | 原始 DENSE | DENSE 加过滤 |
| --- | ---: | ---: |
| 正例 Recall@5 | 11/12，91.7% | 11/12，91.7% |
| 正例 MRR@5 | 0.917 | 0.917 |
| 同义正例命中 | 4/5 | 4/5 |
| 自然问句正例命中 | 6/6 | 6/6 |
| 无关问题空结果 | 4/5 | 5/5 |
| 越权或退役引用交付 | 0 | 0 |

两条跨租户问法和一条退役问法在原始 DENSE 中取得的是授权范围内的无关引用，过滤后均返回空。仍漏召的 blind01 在两种策略下均未返回标注的《库存快照规程》第 2 页，排名首位是《冷链库存处置》。预算包括 **20 次 Embedding、378 个输入 Token、¥0.000189 估算费用**。网络请求和用量条目逐条核对，Qwen 对话为 **0**。接口延迟 P95 为 577 毫秒，最长 2,985 毫秒。 [向量定价](https://help.aliyun.com/zh/model-studio/text-embedding-v4) · [隔离服务停止记录](../../local-data/acceptance/rag-b-real-blind/shutdown.txt)

## 回归与版本保护

离线 Maven 测试 **103 项通过、0 项失败、47 项跳过**。跳过的是依赖 MySQL 的 41 项 IAM 集成测试和依赖 RocketMQ 的 6 项入库集成测试。通过项包含非法 `focus` 在已有合法布局时整轮拒绝、布局修复零调用、原冻结集离线回放，以及 DashScope 请求构造检查。 [Maven 摘要](../../local-data/acceptance/ui-b-answer-contract/maven-summary.txt) · [脱敏诊断](../../local-data/acceptance/ui-b-answer-contract/diagnostics.json)

主 Worktree 的 24 个文件和上轮真实验收的 14 份证据逐一通过 SHA-256 核对。盲测开始和结束时的 18080 运行身份一致，版本为 `v1.0.0-r13fix`。2026-12-02 复核时端口未监听，本轮未启停或修改发布实例。盲测隔离进程已停止并保留数据卷。 [版本保护记录](../../local-data/acceptance/ui-b-answer-contract/protection.json) · [历史真实概览截图](../../local-data/acceptance/ui-b-real-pilot/real-overview.png)

## 下次 Qwen 最小预算

针对根因的最小复测建议 **2 次 qwen-plus，费用上限 ¥0.03，Embedding 0 次**。保留原柱状图问句及当前原生流式配置，模型首次自主选择并调用工具，第二次提交最终答复。验收要求 `focus` 合法、同轮证据匹配，并在浏览器柱图呈现两期支付销量 840 和 1,000 件。前次柱图轮的真实用量为 3,777 入和 82 出 Token，按目录单价估算 ¥0.0031856。 [真实问句](ui-b-pilot.json) · [Qwen 定价](https://help.aliyun.com/zh/model-studio/qwen-plus)

如同批补完原来未执行的表格与补货两轮，建议合计最多 **6 次 qwen-plus，¥0.06**，另列 **1 次 Embedding，¥0.005** 用于生效制度查询。按每轮一次工具往返和一次收尾估计，保留既有真实概览证据。遇到业务协议、授权或费用校验错误立即停止。该计划需要新授权。
