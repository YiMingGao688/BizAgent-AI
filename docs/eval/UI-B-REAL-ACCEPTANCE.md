# B 方案真实模型专项验收

## 结论

2026-12-01，共提交四轮计划中的两轮。经营概览通过，柱图轮在 `focus` 枚举校验被拒绝，触发停止条件。表格切换和补货引用两轮未发起，本次专项未通过。验收题目及措辞取自原始 `ui-b-pilot.json`。 [锁定题目](ui-b-pilot.json) · [浏览器、SSE、Trace 与账本](../../local-data/acceptance/ui-b-real-pilot/browser-result.json)

| 用例 | 业务证据 | 首次布局 | 修复 | 浏览器动态展示 | 延迟 |
| --- | --- | --- | --- | --- | --- |
| 七天经营概览 | 通过 | 通过，KPI、折线图、销量贡献柱图 | 未触发 | 通过，从同一任务的历史记录恢复并截图 | 提交到终态 9.876 秒，历史渲染验证 0.617 秒 |
| 两期支付销量柱状图 | 统计工具成功，最终答复拒绝 | 未进入绑定 | 未触发 | 只展示失败状态 | 服务端受理到失败 3.741 秒 |
| 同会话柱图切换表格 | 未执行 | 未执行 | 未执行 | 未执行 | — |
| 补货建议及企业知识引用 | 未执行 | 未执行 | 未执行 | 未执行 | — |

按四轮计划计，业务证据交付 **1/4**，首次布局通过 **1/4**，浏览器动态渲染 **1/4**。唯一进入布局绑定的回答首次即通过。实际修复请求 **0**，可交付答复固定回退 **0/1**。两条实际任务的跨租户 SSE 均返回 404，同租户越权店铺返回 403，跨租户 PDF 返回 404。柱图失败 SSE 无 `result` 事件，观察到的越权或不可信证据交付均为 0。 [概览截图](../../local-data/acceptance/ui-b-real-pilot/real-overview.png) · [柱图拒绝截图](../../local-data/acceptance/ui-b-real-pilot/real-bars-failure.png)

## 实测证据

在独立 Worktree 运行同一 B 构件，后端 18148，Vue 生产预览 18149，模型为北京区 qwen-plus 的原生非思考流式模式，路由为 FIXED。使用只读克隆的存储卷和新初始化业务库。复用制度 PDF 生效版本 1、两个 1024 维向量，PDF SHA-256 与试验原件一致。入库消费者暂停，预算从零开始，补货草案、补货单和新增知识文档均为 0。 [初始状态](../../local-data/acceptance/ui-b-real-pilot/baseline.json) · [真实向量记录](../../local-data/acceptance/ui-b-real-pilot/vector-snapshot.json)

经营概览中模型自主调用统计、趋势及商品销量贡献工具。交付的两期支付件数 **840 / 1,000**，变化 **−160 件（−16%）**，两期金额 **35,516 / 40,500 元**。趋势前后两期 14 个点与克隆后的业务库独立 SQL 对账一致。销量下降贡献首位 SKU-A 减少 120 件。首次脱敏布局保留 `salesTotals.kpi`、`dailyAmount.line`、`skuUnits.bar`。 [独立 SQL 对账](../../local-data/acceptance/ui-b-real-pilot/mysql-business.json) · [布局与拒绝诊断](../../local-data/acceptance/ui-b-real-pilot/layout-diagnostics.json)

柱图轮自主调用一次 `querySalesStatistics`，此轮两次供应商请求均返回 HTTP 200。最终答复可被解析为 JSON，Java 在尝试将顶层 `focus` 解析成枚举时记录 `UNKNOWN_FOCUS`，随后以 `INVALID_RESULT` 结束，`EVIDENCE` 阶段失败。设计中的修复只处理证据已通过时的布局，实际没有发起修复。本轮日志没有记录被拒绝的具体枚举值，柱图轮也没有留下可安全回放的模型布局。 [业务焦点解码](../../backend/bizagent-agent/src/main/java/com/bizagent/agent/harness/AgentResultDecoder.java#L69)

传输审计首轮先读到了错误的日志文件。核对应用日志中两次实际出站后，从同一已持久化任务回放概览，再提交柱图轮。柱图轮的终态由只读任务 API、SSE 回放和 MySQL 核对，避免重发旧问题。运行使用原生默认 `response_format`，供应商 JSON Object 与流式工具调用组合仍属未验证。

## 用量和费用

| 回合 | Qwen 出站 | 输入 Token | 输出 Token | 按单价估算 |
| --- | ---: | ---: | ---: | ---: |
| 经营概览 | 2 | 4,500 | 262 | ¥0.0041240 |
| 柱图 | 2 | 3,777 | 82 | ¥0.0031856 |
| 合计 | **4/9** | **8,277** | **344** | **¥0.0073096** |

JDK 请求日志与用量账本均为 4 条，每条返回 HTTP 200，未观察到自动重试。Token 为供应商回执，费用按北京区非思考输入和输出目录单价估算，账本的缓存 Token 为未知。Embedding 实际 **0/1 次**，费用 **¥0**。剩余请求停止使用。 [实际出站计数](../../local-data/acceptance/ui-b-real-pilot/wire.json) · [百炼 Qwen 定价](https://help.aliyun.com/zh/model-studio/qwen-plus) · [百炼 Embedding 定价](https://help.aliyun.com/zh/model-studio/text-embedding-v4)

## 版本与证据

Harness 及路由相关回归 **61 项通过**。主 Worktree 的 24 个未提交文件逐一通过哈希核对，冻结归档校验一致。18080 仍为 `v1.0.0-r13fix`、原构建时间及模型模式。本次隔离进程和容器已停止，克隆数据卷与证据留存。隔离 Milvus 停机退出码为 137，Docker 的 OOM 标记为 false。 [离线测试](../../local-data/acceptance/ui-b-real-pilot/offline-test-summary.txt) · [版本保护](../../local-data/acceptance/ui-b-real-pilot/protection.json) · [停止记录](../../local-data/acceptance/ui-b-real-pilot/shutdown.txt)

## 真实 RAG 独立盲测拟议预算

独立盲测保留 20 条问句及样本哈希，建议单独授权 `text-embedding-v4` 最多 **20 次、¥0.005**，Qwen 对话 **0 次**。20 条原问共 1,409 个 UTF-8 字节，预留最高 10,000 输入 Token。每题只向量化一次，在同一隔离集合和权限下用同一向量对比原 DENSE 与相关性过滤结果。正例 Recall@5 至少 **11/12**，无关问题的空结果须改善，越权及退役版本交付为 0。此预算和验收与 B 方案调用独立，本轮盲测出站为 0。 [盲测样本](rag-b-blind.json)
