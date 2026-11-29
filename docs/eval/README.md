# RAG 检索评估

评估从真实知识中心接口发起。标注按文档名、版本和 PDF 物理页给出，脚本不把标签发送给检索服务。

| 文件 | 用途 |
| --- | --- |
| [模拟语料](rag-corpus.json) | 两个租户共 23 份三页 PDF。包括同名不同制度、容易混淆的条款、退役版本和恶意文档反例 |
| [开发集](rag-development.json) | 8 条流程与阈值调试问法 |
| [独立评估集](rag-holdout.json) | 57 条冻结问题。带 `online` 的 8 条是本轮授权的真实模型代表样本 |
| [运行脚本](../../scripts/evaluate-knowledge.mjs) | 通过真实 Session、CSRF 和权限调用入库、回填和检索调试接口 |

## 运行方式

使用独立开发数据库、Milvus 数据库和 MinIO 桶。测试模式下显式使用 `-Mode controlled -LocalContextRewrite`，向量为 `TEST_128`，关键词走真实 Milvus BM25。真实模式使用 `text-embedding-v4`、`deepseek-flash` 查询重写及 `qwen3-rerank`，在启动器独立传入各项新授权额度。脚本用 `BIZAGENT_EVAL_PASSWORD` 读取本次隔离评估环境的模拟账号口令。替换示例端口以匹配实际评估实例。

```powershell
node .\scripts\generate-knowledge-samples.mjs --rag-eval
node .\scripts\evaluate-knowledge.mjs http://127.0.0.1:4185 seed test
node .\scripts\evaluate-knowledge.mjs http://127.0.0.1:4185 eval test development
node .\scripts\evaluate-knowledge.mjs http://127.0.0.1:4185 eval test holdout
```

切为真实模型后，先用 `seed real` 发布独立的真实向量语料，再用 `eval real holdout` 跑冻结的在线样本。重复 seed 跳过已发布的版本。评估程式不调用审批或业务写接口。产生的 PDF、原始结果和延迟记录保存在 `backend/target/round9-verification`。

## 计量

- Recall@5 以标注页为基准，MRR@5 取首个命中页的倒数，Precision@5 将空位计入分母。只有正样本进入这三项，负样本单独看空结果比例。记录无关、退役和跨租户等类别。服务不可用单列。
- 分别统计检索服务总耗时的 P50 和 P95，保留各阶段毫秒值与发生的供应商调用。输入 Token 乘华北 2 的公开单价计算 Embedding 与 Rerank 估算值。DeepSeek 估算使用峰时未缓存输入及峰时输出作为上限，供应商缺失的 Token 用量单列。账单以供应商为准。 [百炼计价](https://help.aliyun.com/zh/model-studio/model-pricing) · [DeepSeek 计价](https://api-docs.deepseek.com/quick_start/pricing/)
- 离线评估中的重排降级不会计为真实重排，自动补全前文也单独标记。线上 8 条样本只作为真实联调和小样本对照。完整正样本的 PRD 目标仍需用获准的真实模型额度验证。

## 调用链

```mermaid
flowchart LR
    User["知识管理调试或 searchKnowledge 工具"] --> Gate["服务端会话及库范围复核"]
    Gate --> Dense["Embedding → Milvus 余弦召回"]
    Gate --> BM25["Milvus Jieba → BM25 关键词召回"]
    Dense --> Filter["MySQL 生效版本和切片核验"]
    BM25 --> Filter
    Filter --> RRF["RRF 融合与切片去重"]
    RRF -->|证据不足且启用| Rewrite["最多一次补充查询，保留原问与原召回"]
    Rewrite --> Filter
    RRF --> Rank["可选 Qwen3-Reranker"]
    Rank --> Delivery["当前授权再次校验，交付 PDF 版本与物理页"]
```

## 真实三模型评估

8 条冻结样本中有 6 条正样本、1 条无关问题、1 条退役文档问题。此表用 5 个策略独立执行，同策略先后用时受本地资源与供应商网络影响。

| 检索策略 | Recall@5 | MRR@5 | Precision@5 | 负样本空结果 | P50 / P95 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 真实向量 | 83.3% | 0.833 | 16.7% | 1/2 | 186 / 349 ms |
| BM25 | 66.7% | 0.556 | 13.3% | 1/2 | 36 / 55 ms |
| 混合 | 83.3% | 0.639 | 16.7% | 1/2 | 204 / 395 ms |
| 混合 + 真实重排 | 83.3% | 0.833 | 16.7% | 2/2 | 432 / 589 ms |
| 真实重写 + 混合 + 真实重排 | 100% | 1.000 | 20.0% | 2/2 | 458 / 1523 ms |

- 到货核对问法 `h07` 的正确物理页从融合第 2 位前移到真实重排第 1 位。重复支付问法 `h21` 的正确条款也在重排后到达首位。短追问 `h30` 补充“恢复条件 资格要求 优惠券”后找回《优惠券退还办法》版本 1 第 2 页。
- 在线评估实际使用 Embedding 33 次、409 输入 Token；DeepSeek 重写 2 次、306 输入和 17 输出 Token；Rerank 14 次、17,528 输入 Token。按记录用量估算，分别约 ¥0.0002045、≤ $0.0001122、¥0.008764。此项费用表按 40 次策略评估统计，入库、页面实测和 Generative UI 复测另计。
- 实测跨租户库及退役 PDF 返回 404，普通运营调试返回 403，全部追踪与结果中的跨租户和退役版本交付为零。确定性回归验证重排预算用尽和上游非法排序。浏览器结果使用真实百炼模型。 [原始结果及候选排名](../../backend/target/round9-verification/metrics-real-holdout.json) · [真实浏览器记录](../../backend/target/round9-verification/browser-debug-real.json) · [实际页面](../design/rag-retrieval-debug.png)

## 完整冻结集的本机对照

使用 50 条正样本和 7 条负样本。稠密通道使用 128 维测试向量。BM25 与融合结果来自真实 Milvus；启用重排的两行在重排关闭时显式回退。“上下文补充”使用本地模式。此表用于比较本机检索链路。

| 检索策略 | Recall@5 | MRR@5 | Precision@5 | 4 条无关问题空结果 | P50 / P95 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 测试向量 | 28% | 0.270 | 5.6% | 4/4 | 29 / 54 ms |
| BM25 | 82% | 0.773 | 16.4% | 2/4 | 35 / 64 ms |
| 混合 | 82% | 0.760 | 16.4% | 2/4 | 52 / 105 ms |
| 混合 + 重排关闭回退 | 82% | 0.760 | 16.4% | 2/4 | 55 / 114 ms |
| 本地上下文补充 + 混合 + 重排关闭回退 | 86% | 0.790 | 17.2% | 2/4 | 55 / 111 ms |

阈值 3 来自开发集。冻结集对照中，关键词 Recall@5 保持 82%，无关空结果从 0/4 提升到 2/4。285 次请求均未交付跨租户或退役版本，模型计费为零。 [完整冻结结果](../../backend/target/round9-verification/metrics-test-holdout.json) · [阈值校准前对照](../../backend/target/round9-verification/metrics-test-before-calibration.json)
