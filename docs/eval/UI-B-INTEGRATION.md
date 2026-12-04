# B 版布局与 DENSE 佐证专项验证

日期 2026-12-01。试验位于独立的 BizAgentAI-b-integration Worktree，基线为 5764abb，加上此前已经复核的 24 文件冻结修复。原 A2UI Worktree 和 V1.0 发布实例继续保留。本轮执行的供应商付费请求为 0。

## Generative UI 集成

模型提议使用输入版本 2，叶子只接受白名单中精确的 widget 枚举和可选的同轮引用。标题、组件、展示口径以及可绑定的事实类型由 AgentUiBinder 的同一表定义。BusinessHarness 的提示词直接取该表，AgentResultDecoder 先完成业务证据校验再进入布局绑定。交付给 Vue 的 UI 版本仍为 1，继续通过原 SSE、历史消息、SchemaRenderer 和 ECharts 渲染。未知枚举、额外字段、伪造数值与引用走明确的拒绝或固定回退。

可选修复由 bizagent.ui.layout.repair 启用，默认关闭。仅当业务答复已经核验而布局无效时，同一模型最多追加一次纯布局请求，共享分析时限、用量记录和预算。修复请求的工具列表为空，无模型切换。原业务值、证据引用及补货建议保持原样，现行授权再次复核后才交付。伪造引用回退到已核验事实，撤权时拒绝整个结果。

隔离验收可启用 bizagent.ui.layout.diagnostics。日志记录任务 ID、BIND 或 REPAIR、错误代码、JSON 位置及有限布局形状。已知 UI 命名可见，任意字串、dataRef、非协议字段名、用户问题、模型正文和知识原文不写入诊断。无法解析的 JSON 只记错误分类。Usage 仍以 ai_model_usage 的供应商回执字段为准，缺失保留未知。已有字段诊断例如 WIDGET_UNKNOWN at ui.nodes[0].widget。

这里的合法组合约束由提示词和 Java 执行。qwen-plus 非思考模式有 JSON Object 支持，官方严格 JSON Schema 名单未列该别名。本轮沿用已验证的 Qwen 流式 Tool Calling 参数；JSON Object 与当前原生适配器、工具同时使用的供应商行为待独立验证。 [百炼结构化输出文档](https://help.aliyun.com/zh/model-studio/qwen-structured-output)

### 受控端到端结果

使用 MySQL 8.4、MinIO、Milvus TEST_128、可控模型、正式 Vue 构建和 Edge，通过应用登录与 SSE。四个回合均使用真实业务查询组件。补货 PDF 两页原件 SHA-256 与上传文件一致。页面刷新还原建议和原页引用，四个任务共计 8 次受控模型交互，刷新未触发新推理。补货草案和订单写入均为 0。

| 指标 | 本次受控结果 | 真实 Qwen |
| --- | --- | --- |
| 首次布局绑定 | 4/4 | 待授权 |
| 修复后通过 | 主场景无修复。3 次注入修复中 2 次布局绑定通过、1 次最终交付。其余两次分别为伪造引用回退和撤权拒绝 | 待授权，分母为实际发出的修复请求 |
| 浏览器实际动态渲染 | 4/4，四条 SSE 订阅均返回 200 | 待授权 |
| 固定回退 | 主场景 0/4，负例单列 | 待授权 |
| 真实供应商 Usage | 0 次调用，仅有标记为 CONTROLLED 的模拟用量 | 待授权 |

页面复核了经营组合组件、柱图与表格同为 840/1,000 件且差 −160 件，以及 SKU-A 可售 20 件、七日销量 120 件、覆盖 1.17 天、建议补货 100 件和生效政策第 2 页。可控模型的表格切换使用原已支持的对话短句，真实验收的自然措辞单独锁定。 [验收问题](ui-b-pilot.json) · [浏览器和 SSE](../../backend/target/b-integration/browser-ui-b.json) · [布局诊断及 Usage](../../backend/target/b-integration/ui-b-audit.json)

## DENSE 过滤实际集成

保留 DENSE 策略名、稠密排序和 0.35 的真实向量基础门槛。真实空间下，明确单据和制度编号需由当轮已授权正文完整匹配。多个编号都要有对应证据，全角形式可归一化。SKU 作为经营对象可引用通用制度。无编号且最高余弦低于 0.40 时，只读本地 BM25 和 Jieba 分词，在少量授权候选中核对有效实词，佐证应与拟交付的稠密证据属于同一生效文档版本。关键词索引或分词不可用时，弱候选返回证据不足。强候选保持原顺序，所有证据和佐证再次复核授权与生效版本。

集成版以候选是否有同版本的实词佐证为准，避免为请求扫描全部语料计算词频。BM25 候选最多为当前返回上限，保留原召回空间边界。TEST_128 的正常运行默认不启用此过滤；盲测使用 Java 生产过滤逻辑对同一批测试向量候选做开关对照。

| 证据 | Recall@5 原始 → 过滤 | 无关空结果 原始 → 过滤 | 全部负例空结果 原始 → 过滤 |
| --- | --- | --- | --- |
| 57 条原冻结集，已留存真实 DENSE Top5 | 48/50 → 48/50 | 2/4 → 4/4 | 4/7 → 7/7 |
| 20 条新盲测，本地 TEST_128 候选 | 2/12 → 2/12 | 3/5 → 5/5 | 5/8 → 8/8 |

原冻结集和实测分数哈希均保持原值。回放前从原隔离验收存储只读核对 69 个物理向量的摘要、66 个生效切片及其 MySQL 正文哈希，取得同一集合的真实 BM25 和实际分词。回放执行生产 KnowledgeRetrieval 代码，使用快照替代首次 Embedding 和授权数据源调用。租户和退役引用交付数为 0。独立盲测只覆盖过滤行为，2/12 的可控候选命中率不足以验收真实同义和自然语言召回。新版过滤器的真实独立样本质量仍待验证，本轮主要预算只用于 B 版页面。 [独立盲测](rag-b-blind.json) · [逐条 Java 回放](../../backend/target/b-integration/rag-java-results.json)

## 仅 B 方案的最小付费预算

三场景四轮。使用北京区 qwen-plus 非思考与 FIXED，保留自然语言输入，由模型选择工具和布局。按七天经营概览 2 次、柱图及切表 4 次、补货建议及引用 2 次估算。复用已入库的真实制度向量，单次 Embedding 用于补货制度检索。对审批入口只读检查，测试期间不提交草案或补货单。

| 供应商 | 预计请求 | 建议请求上限 | 建议费用上限 |
| --- | ---: | ---: | ---: |
| qwen-plus | 8 | 9 | ¥0.10 |
| text-embedding-v4 | 1 | 1 | ¥0.005 |
| 合计 | 9 | 10 | **¥0.105** |

第 9 次 Qwen 额度用于必要的模型自主工具往返或一次纯布局修复。额度按整批计，启用修复时仍受同一上限约束。每轮最多一次修复，SDK 自动重试与跨模型切换关闭。按历史真实平均用量估计 8 次 Qwen 约 21,279 输入和 1,167 输出 Token，费用约 ¥0.0194；项目执行前按实际请求预留，并以供应商 Usage 核销。Embedding 单次 8,192 输入 Token 的保守估算为 ¥0.004096。 [Qwen 定价](https://help.aliyun.com/zh/model-studio/qwen-plus) · [Embedding 定价](https://help.aliyun.com/zh/model-studio/text-embedding-v4)

通过规则为 4 轮证据全部正确，首次布局至少 3/4，浏览器 4/4 动态渲染，固定回退 0/4。表格须保留柱图周期和支付件数，补货引用须指向真实生效 PDF 页。每轮记录初稿、首绑、修复和回退单独结果。无修复可测时分母为 0，明确记未触发。发生预算预留不足、上游状态及用量不明、超时或限流、证据/权限失败、两轮连续布局失败及写入副作用时停止。结果按实际执行的分母计。只在付费专项完成且评审认可后准备合并、正式归档和发布实例升级。

## 回归证据与版本核对

离线 Maven `verify` 完成，139 项中 133 项通过、6 项 RocketMQ 集成测试跳过。41 项隔离 MySQL 的 IAM、SSE 与审批测试均通过。前端 `npm test` 两项通过，`npm run build` 通过，Vite 保留既有图表包体积提示。 [Maven 摘要](../../local-data/acceptance/ui-b/maven-summary.txt) · [前端构建](../../backend/target/b-integration/frontend-build.log)

根目录主 Worktree 的 24 个未提交文件逐一通过 SHA-256 对比，既有归档哈希复核通过。18080 仍返回发布标识 `v1.0.0-r13fix` 和原构建时间。隔离服务已停止，MySQL、MinIO 与 Milvus 数据卷均保留。隔离 Milvus 在显式停机后退出码为 137，Docker 的 OOM 标记为 false，此前检索与回放已完成。 [版本核对](../../local-data/acceptance/ui-b/protection.json)

本轮的脱敏布局诊断、回放输入与结果、浏览器证据和截图已复制到构建目录之外，以便后续复测。 [文件哈希](../../local-data/acceptance/ui-b/sha256.json) · [布局诊断](../../local-data/acceptance/ui-b/layout-diagnostics.json) · [经营概览](../../local-data/acceptance/ui-b/ui-overview.png) · [柱图](../../local-data/acceptance/ui-b/ui-bars.png) · [表格](../../local-data/acceptance/ui-b/ui-table.png) · [补货引用](../../local-data/acceptance/ui-b/ui-replenishment.png)
