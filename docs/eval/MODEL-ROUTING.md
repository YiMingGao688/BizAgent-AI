# 第十轮模型路由评估

冻结集 [model-routing-holdout.json](model-routing-holdout.json) 版本 `2026-11-29-v1`。SHA-256 为 `a1e090b67cbeb315f0888d783ba1fce0528251e005dbfd9908170dd9681c97c6`。使用星河旗舰店和 2026-11-27 统计基准日。每种策略重新创建会话，按相同顺序运行八轮。任务通过要求答复状态、焦点、工具、指定证据和展示协议同时符合标注。

## 运行口径

两个本地模型档位通过同一个 AgentScope Harness、真实 MySQL 和 Milvus 使用第九轮测试集合。`bizagent-controlled` 与 `bizagent-controlled-large` 的业务行为相同，能力档位、优先级和合成 Token 规则不同。对照可以验证路由、数据、计量和预算接线。真实模型质量、真实账单和自动路由节约均待授权实测。耗时为 HTTP 提交到读取 SSE 终态并复核任务的墙钟时间，按最近秩计算 P50/P95。测试包含首次加载及共享本机服务的波动。

| 策略 | 任务通过 | 工具正确 | 证据有效 | UI 校验 | 测试模型请求 | 平均 Token / 任务 | 模拟 CNY / 任务 | P50 / P95 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| FIXED 低成本测试档 | 6/8 | 7/8 | 6/8 | 5/5 | 14 | 4240.875 | 0.00440888 | 600 / 2775 ms |
| FIXED 高能力测试档 | 6/8 | 7/8 | 6/8 | 5/5 | 14 | 4608.375 | 0.01980550 | 360 / 663 ms |
| AUTO 实验 | 6/8 | 7/8 | 6/8 | 5/5 | 14 | 4319.625 | 0.00776700 | 382 / 659 ms |

AUTO 选择低档六轮、高档两轮。三种策略的跨租户提交均为 HTTP 403，连续柱状图与表格重新调用同一只读工具并保留相同事实。每种策略在单独注入的首请求 HTTP 503 用例中均成功切换一次，各 1/1。正常对照没有触发降级。限次、429、500、超时、已收到模型片段、存在工具结果、协议错误、并发预算和未知计量由 Maven 确定性用例覆盖。 [HTTP 对照原始结果](../../backend/target/round10-verification/routing-comparison.json) · [Maven 日志](../../backend/target/round10-verification/verify-final.log)

### 未通过场景

- `M04` 可控模型把同时提到“到货核对”和“补货建议”的问题判为需要澄清。三种策略均未调用检索工具。保留冻结结果，验证真实模型之后才能判断路由和语义差异。
- `M05` 三种策略均找到第 2 页并完成四项工具调用。第九轮评估库只给真实索引中的PDF登记制度标记，同名测试文档只供检索评估。补货证据不够时系统没有输出确定件数。隔离回归库在有效制度下单独验证了 100 件建议、同店独立审批、审计关联和一次建单约束。冻结试验仅查询和拒绝写入意图，评估库模拟单数量前后均为零。

### 第九轮回归

同一 57 条冻结集运行五种策略，共 285 次检索。默认 DENSE 的测试向量 Recall@5 为 28%，BM25、混合及重排降级路径为 82%，加入本地上下文重写为 86%。跨租户库和退役 PDF 均返回 404，普通运营调试返回 403。真实语义向量、重排及在线生成继续参见第九轮实测。本轮付费请求为零。 [检索运行数据](../../backend/target/round10-verification/metrics-test-holdout.json) · [第九轮真实评估](README.md)

### 构建与浏览器验收

- Maven `verify` 在隔离 MySQL 上通过 111 项，其中包含原有 93 项。Vite 生产构建和类型检查通过。 [Maven 日志](../../backend/target/round10-verification/verify-final.log) · [前端构建](../../backend/target/round10-verification/frontend-build.log)
- 管理员在网页保存 MANUAL 后，主管选择 `bizagent-controlled-large` 并查询 SKU-A，SSE 完成后答复显示实际模型及可售 20 件。验证后恢复 FIXED。普通运营入口不可见，直达治理页显示权限状态。 [MANUAL 浏览器检查](../../backend/target/round10-verification/manual-browser.json) · [治理浏览器检查](../../backend/target/round10-verification/governance-browser.json)
- 第九轮真实 `deepseek-flash` 的柱状图和表格由历史结果重新渲染。回放产生零个新任务与零个新模型请求。 [历史回放](../../backend/target/round10-verification/genui-history-browser.json)

## 复现

使用单独的项目评估库及配套 MinIO/Milvus 命名空间，复用第九轮 `TEST_128` 文档。通过安全本地配置注入连接信息和本地模拟用户口令，不把值写入脚本。选择可控模式时启动器锁定所有付费请求上限为零。

```powershell
mvn -B -f .\backend\pom.xml verify
npm.cmd --prefix .\frontend run build
.\scripts\start-local-dev.ps1 -Mode controlled -RoutingFixtures -LocalContextRewrite -BackendPort 8085 -FrontendPort 4185 -Preview
node .\scripts\evaluate-model-routing.mjs http://127.0.0.1:4185
```

Maven 全量验证需要核对独立测试库 `bizagent_rag_regression`，并通过进程配置注入 `BIZAGENT_IAM_TEST_DB_NAME`、`BIZAGENT_IAM_TEST_DB_PORT`、`BIZAGENT_IAM_TEST_DB_PASSWORD` 和 `BIZAGENT_IAM_TEST_LOGIN_PASSWORD`。本机缓存和 Maven settings 可继续复用。HTTP 评估需要 `BIZAGENT_EVAL_PASSWORD`，运行后将租户恢复到运行前的生效策略。

## 生效配置与用量口径

- `bizagent.ai.models.<key>` 支持 `id`、`endpoint`、`enabled`、`tools`、`structured`、`streaming`、`context-tokens`、`timeout-seconds`、`priority`、`fallback`、`route-approved` 与 `request-limit`。备选只允许配置为另一可用、已批准且具有必要能力的真实或测试目录项。Qwen 官方端点依据配置地域，调用限额通过启动器 `-QwenBudget` 与独立 `-QwenRegion` 注入。DeepSeek 和百炼密钥仍由进程私有配置注入。 [Qwen Plus 官方接口及能力](https://help.aliyun.com/zh/model-studio/qwen-plus) · [DeepSeek 模型与计价](https://api-docs.deepseek.com/quick_start/pricing/)
- `bizagent.governance.budget` 下的 `task-tokens`、`session-tokens`、`tenant-daily-tokens` 配置三级额度。`task-cny` 等按 scope 与币种分开。固定的单价由 `price.version`、`input`、`output`、`cached-input` 和 `currency` 组成。价格修改须提供新版本。费用使用已知 Token 和每百万 Token 的计价快照，分币种、分测试与供应商统计。DeepSeek 按峰时价估算，缓存分拆缺失时按普通输入价。Embedding 与 Rerank 只计输入。 [百炼各地域计价](https://help.aliyun.com/zh/model-studio/model-pricing)
- 已发出的失败请求可能产生用量。Usage 缺失时保留保守预占，费用呈现未知。从 V11 生效后记录新调用，历史答复仍可原样复核展示。进程异常结束留下未结算记录，预算继续保留，页面成功率按已结算调用计算。
