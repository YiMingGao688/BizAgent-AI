# RocketMQ 异步知识入库

## 部署与复现

运行组合为 Windows 11、Java 21、Spring Boot 4.1.3、官方 Java SDK `org.apache.rocketmq:rocketmq-client-java:5.2.1`、RocketMQ 5.5.0、MySQL 8.4.13、Milvus 2.6.27 和项目 MinIO。官方镜像仓库当前可拉取 5.5.0，5.5.1 有官方发行记录。采用 SDK 的 `Producer` 和 `SimpleConsumer`，绕开 Spring RocketMQ Starter 的旧代际自动装配。Resolve、依赖树、真实收发以及 Spring 集成测试分别留档。 [Java SDK 发布](https://github.com/apache/rocketmq-clients/releases/tag/java-5.2.1) · [官方镜像](https://hub.docker.com/r/apache/rocketmq/tags) · [RocketMQ 本地模式](https://rocketmq.apache.org/docs/deploymentOperations/01deploy/)

`deploy/knowledge-mq` 用单 NameServer 和同进程 Broker/Proxy。只向宿主 `127.0.0.1:28081` 发布 gRPC，Broker 确认时同步刷盘，状态放在项目专属存储卷。同一组和 Topic 只服务一个目标数据库。当前布局用于本机开发。部署到其他节点需要独立验证可达路由、认证、TLS、容量及高可用。

在已安装项目依赖、MySQL、Milvus 和 MinIO 的工作区，从根目录运行以下命令。将连接注入已有的本地安全配置。隔离验证用 MySQL `bizagent_kb_mq_test`、Milvus 数据库 `bizagent_r11_mq` 和 MinIO 桶 `bizagent-r11-mq`。

```powershell
.\scripts\start-knowledge-mq.ps1
mvn -B -f .\backend\pom.xml verify
npm.cmd --prefix .\frontend run build
.\scripts\start-local-dev.ps1 -Mode controlled -KnowledgeQueue rocketmq -BackendPort 8086 -FrontendPort 4186 -Preview
node .\scripts\evaluate-knowledge-mq.mjs http://127.0.0.1:4186 enqueue batch-local 10
node .\scripts\evaluate-knowledge-mq.mjs http://127.0.0.1:4186 wait batch-local
```

HTTP 驱动使用 `BIZAGENT_EVAL_PASSWORD` 读取隔离演示口令。Maven 真实 MQ 用例通过 `BIZAGENT_MQ_TEST=true` 启用，读取与既有数据库测试相同的凭据变量，以及本机 MinIO 授权变量。运行这些用例前停止相同消息组的另一个本机测试应用。离线开发可以选择 `-KnowledgeQueue database`，通过同一 Outbox 状态机直接领取。RocketMQ 模式的连接失败会进入持久退避。

## 调用链与确认时机

```mermaid
flowchart LR
    Post[上传 PDF 与当前管理权限] --> Object[保留版本原件键和 MinIO 校验值]
    Object --> Tx[MySQL 提交任务和 Outbox]
    Tx --> Relay[有界发送与确认]
    Relay --> MQ[Broker 持久消息]
    MQ --> Claim[单消费者领取和数据库租约]
    Claim --> Check[复核账号版本及租户店铺权限]
    Check --> Parse[Tika 页码和稳定切片]
    Parse --> Vectors[预算核验 Embedding 和 Milvus]
    Vectors --> Publish[发布版本和完成消息状态]
    Publish --> Ack[提交后 ACK]
    Claim --> Retry[可恢复失败排程或业务死信]
    Retry --> Ack
```

- `V13` 在既有版本和任务表补充受理人、账号版本、作用域关联、当前事件、租约、领取令牌和付费标记，并增加 Outbox。入队与活动消息记录同事务提交。旧版在途任务缺少后台授权资料，迁移将其保留为可人工检查的失败态。
- Broker 只持有 36 个 ASCII 字节的事件 UUID。消费者用该编号恢复可信范围、只领取生效事件。关键阶段续租，发布时事务锁定文档和 IAM 授权并重验领取令牌。切片和向量沿用版本稳定键，发布指针决定检索可见性。替换、撤销和重复投递受到同一条件保护。
- 业务临时错误每次人工受理最多领取三次，两次退避按默认 5 秒、10 秒排程。应用持久化下一事件或失败后才确认原消息。持久终态的业务死信由独立 Topic `BizAgentKnowledgeIngestDead` 转发。RocketMQ 自身的未确认重投用于消费者中断或 MySQL 无法提交，Group 重试上限独立配置。已发未领超时由 Outbox 有限补发。
- 对明确限流且没有之前的付费结果，可排程重试。发送前记录付费标记，超时未知、进程退出或已付费批次之后的失败进入人工核对。普通重试和同内容重复上传都会检查该标记。Trace 贯穿入队、发送、消费、重试、向量化和发布。所有测试请求使用测试向量或确定性异常注入。

## 真实中间件实测

运行环境是 15.69 GiB Windows 机器。测试使用真实 MySQL、RocketMQ、MinIO 和 Milvus，向量为 `TEST_128`。模型相关额度均为零。日志里的 Embedding 限流和超时由测试注入。安装与运行时未修改系统设置或清理已有服务数据。

| 场景 | 结果 | 实测证据 |
| --- | --- | --- |
| 单份 PDF | 通过 | `QUEUED` 到 `READY` 3.639 秒，发布 2 页、2 切片，下载 SHA-256 与上传原件一致。 |
| 10 份并发上传 | 通过 | HTTP 提交到全部 `READY` 3.265 秒，约 3.06 份/秒。数据库 Trace 单份 P50 1.727 秒、P95 3.033 秒，按最近秩统计。页面采样峰值为 1 个在途任务，全部只领取一次。 |
| Broker 停机与补发 | 通过 | 停机期间新增 8 份，MySQL 保存 8 条 `PENDING`，发布数为 0，采样时已记录一条 `MQ_SEND_FAILED`。执行 Broker 启动命令至 8 份全部 `READY` 且原件校验通过约 67.837 秒，期间应用进程未重启，6 条经历了重新发送。 |
| 消费者进程中断 | 通过 | 强制结束时，版本 39 为 `PARSING`，领取次数 1，租约仍有效。同一数据库恢复后以 `CONSUMER_INTERRUPTED` 重新入队，第二次领取完成，30 页、150 个切片。Milvus 按版本实查也为 150 个向量。版本 38 同批完成。版本 39 从受理到终态 27.410 秒，包含重启及租约等待。 |
| Milvus 停机与恢复 | 通过 | 版本 40 首次领取后进入 `RETRY_WAIT / VECTOR_UNAVAILABLE`。执行 Milvus 启动命令后约 9.452 秒，第二次领取完成，发布 2 页、2 切片。 |
| 知识中心 | 通过 | 1440 px 浏览器显示 10 份入库完成、详情页数和 Trace。此次浏览未采到控制台错误或失败资源。 [实际截图](../design/knowledge-mq-ingestion.png) |

同批处理时 NameServer 约 52 MiB，Broker/Proxy 约 434 MiB，MinIO 约 90 MiB，Milvus 约 189 MiB。应用 Java 工作集约 506 MiB，当时宿主机可用内存约 2.10 GiB。单消费者和短批为本机验证基线，上列耗时适用于该样本及当时环境。

本地 Broker 地址最终使用 `127.0.0.1:28081`，与 Proxy 容器端口一致。RocketMQ 日志和 `mqadmin clusterList` 确认 Broker `V5_5_0`，`updateTopic` 和 `updateSubGroup` 确认两条 Topic 与一个消费组。真实断连触发 SDK 的 gRPC 运行时异常。发送边界补齐该异常及 SDK 初始化失败的持久退避，随后复测通过。 [SDK 官方说明](https://rocketmq.apache.org/docs/featureBehavior/10consumerretrypolicy/)

运行明细保存于 `backend/target/round11-verification/`。`rocketmq-start.txt` 记录 Topic 和组配置；`single-duration.txt`、`batch-durations.txt` 记录时长；`broker-confirmed-offline.txt` 与 `broker-confirmed-recovered.txt` 记录积压及状态；`consumer-crash-active-crash.txt` 与 `consumer-crash-active-recovered.txt` 记录租约恢复；`milvus-stop-resume-offline.txt` 与 `milvus-stop-resume-recovered.txt` 记录向量服务恢复。该目录由 Git 忽略。

## 自动化回归与交付范围

- Maven `verify` 通过 115 项，失败和跳过均为 0。原 111 项继续通过，包含经营问答、审批和并发执行，以及权限、证据和 SSE。新增 4 项使用真实 Broker、MySQL、MinIO、Milvus。前端 `npm run build` 成功。详细用例见 `verify.log` 与 `frontend-build.log`。
- 测试经真实 Broker 多次重播同一 UUID，已发布、替换和删除版本的领取次数保持不变。第 1 页引用来自实际检索。外租户读文档返回 404，运营用户调用重试返回 403。受理人入库中被禁用时，任务终态为 `DENIED`。
- Embedding 注入限流、超时再恢复时，分别持久化原因并在第 3 次领取发布。连续限流耗尽 3 次后发布业务死信。管理员重试生成新事件并完成同一个版本，旧事件再次发送也不重复领取。模拟付费响应未知时，任务只领取 1 次，重试接口与同内容重传均返回 409。
- `mqadmin topicStatus` 查看本机业务死信 Topic，得到 3 条真实消息。分别对应测试中的限流耗尽、付费用量需核对、受理账号撤权。本轮核验了应用业务死信和未确认任务的租约恢复。Broker 原生 `%DLQ%` 耗尽、多节点故障转移和高可用未实测。 [RocketMQ 重试定义](https://rocketmq.apache.org/docs/featureBehavior/10consumerretrypolicy/)
- V13 在隔离库成功迁移。最终复核待发和已发送未完成的入库任务均为零，供应商模型调用和补货单数量均为零。真实 Embedding、Qwen 的批量延迟及费用仍待授权验证。`durable-proof.txt` 保存迁移、死信、账目及一次进程中断的 Trace。

冻结的 RAG 五策略用本轮应用重新入库并运行 57 × 5 次。285 个请求均得到正常业务返回，未交付越权或退役结果。退役 PDF、跨租户知识库和普通运营调试分别返回 404、404、403。与第十轮隔离运行比较，默认 DENSE 的 Recall@5（0.28）、MRR@5（0.27）及负样本空结果（7/7）一致。四个含 BM25 的策略 Recall@5 保持一致，MRR@5 有约 0.01–0.02 的差异，负样本空结果从 4/7 到 3/7。两轮使用不同 Milvus 库，本轮共享集合还包含故障样本。Milvus 的 BM25 依赖集合词频与平均文档长度，因此这些差异需要用相同集合快照进一步归因。评估以 `TEST_128`、本地重写和重排停用状态运行。`rag/metrics-test-holdout.json` 保留逐条数据。 [Milvus BM25 评分](https://milvus.io/docs/bm25-function.md)
