# V1.0 受控升级与回滚操作方案

**维护操作手册。** 本次切换的旧版本为 `v1.0.0-r13fix`。待发布候选为已经验收的 `v1.0.0-rc20261203`，采用 `CONTROLLED / TEST_128` 和 DENSE。生产操作使用下述顺序，镜像、配置和同批卷按一套版本记录。 [镜像清单](FINAL-RC.md) · [Compose 指南](DEPLOYMENT.md)

## 发布前检查

1. 校验受控归档的 SHA-256，核对归档内两个应用镜像及 MinIO 的 ID。只有当前 Docker 缺少镜像时才从归档执行 `docker image load -i <镜像归档>`，随后以 `docker image inspect` 核对。镜像架构为 Linux amd64。其余基础设施按 Compose 固定摘要核对本地镜像。升级全程使用原有已验收的应用镜像。
2. 对旧项目只读记录项目名、镜像 ID、已发布端口、挂载卷、现行配置及 Flyway 版本。对新项目用 `docker compose config --quiet` 校验，而后在安全进程内核对渲染后的服务、内网、端口和卷。保留相同 Nginx 入口协议，同机两个项目使用独立地址池。真实模型叠加文件停用，核对供应商 Key 未注入、受控模式与测试向量匹配。
3. 在空数据卷的新项目先运行已验收镜像，使用 `18182/28182` 或经核对的空闲回环端口。运行 `verify-release.mjs <origin> <release.env> smoke` 及受控测试。这里可以执行模拟授权、RAG 和审批用例。确认同源头、Session/CSRF、SSE 完成与重连、撤权、既有原文查询和零付费出站。

## 维护窗 · 备份和恢复演练

以下步骤涉及现有服务停机和数据恢复，在正式授权及维护窗开始后执行。PowerShell 示例运行于项目根目录，请先逐项核对项目、目录、端口和镜像。

1. 暂停旧入口的新请求和写入，等正在执行的业务和获准消费停止推进。记录最后一次对账结果，包括销售基准日、历史任务与回执数、未完成任务、MQ 和 Outbox 位置、待付费核对项，以及当前 18080 与 28086 的占用。未确定的 MQ 或付费状态保持原样，留给恢复后的对账。
2. 从经过核对的旧 Compose 参数停止 `bizagent-final`。确认该项目所有常驻进程已退出并保存 Milvus 日志。使用当天唯一标签执行冷备。备份文件和私有凭据分别存放，校验每个文件的哈希并保留旧镜像与原配置。

   ```powershell
   # $oldCompose 为从原部署核对的项目名、环境文件与 Compose 参数。
   docker compose @oldCompose stop
   docker ps --filter label=com.docker.compose.project=bizagent-final
   $backupLabel = 'v1-release-' + (Get-Date -Format 'yyyyMMdd-HHmmss')
   node scripts/compose-state.mjs backup bizagent-final $backupLabel
   ```

3. 在另一个从未启动过的 Compose 项目恢复这五卷，再导入与备份配套的私有凭据。两个应用镜像使用 `v1.0.0-rc20261203`，入口先用新的回环端口。启动前核对原件存储、MySQL 和 Broker 的存量快照。对恢复后的 MySQL 再比对 Flyway、原业务记录、历史消息、补货单和审批回执。

   ```powershell
   node scripts/compose-state.mjs restore bizagent-v1-control $backupLabel
   # $newCompose 仅指向 bizagent-v1-control 的环境和 Compose 参数。
   docker compose @newCompose config --quiet
   ```

4. 首次检查恢复应用时，关闭 Web 入口。应用需完成自身初始化，然后对恢复库临时启用写入保护，再开放冒烟入口。在两份标准 Compose 之后叠加恢复核对配置，暂用 `database` 和 `false`。两个变量需要同时设置。现有 RocketMQ 模式下单独关闭消费仍会发送 Outbox。MySQL 恢复扫描仍会处理已过期任务，需与启动前状态对账。在恢复副本上进行以读取为主的验收，避免使用会生成模拟数据的 `demo` 或会写入授权的 `smoke`，这些用例应在前一步空卷演练。比对在途任务、索引、退役制度、权限及历史快照。

   ```yaml
   services:
     backend:
       environment:
         BIZAGENT_KNOWLEDGE_INGEST_TRANSPORT: database
         BIZAGENT_KNOWLEDGE_INGEST_CONSUME: "false"
   ```

## 切换与放行

1. 恢复副本通过数据与权限检查后，从新项目移除恢复核对叠加配置，恢复已验收的 RocketMQ 入库配置。核对 Broker 路由、消费组和第一批待处理记录。已知待核对的付费任务保持暂停。
2. 确认旧项目已退出，`18080/28086` 无占用。把新项目的回环入口调整为原端口，再执行 `docker compose @newCompose up --no-build --pull never -d --wait --wait-timeout 240`。检查 Web 和后端镜像 ID、`X-BizAgent-Expected-Release` 与 `/api/runtime` 都指向 `v1.0.0-rc20261203`，并验证 `CONTROLLED / TEST_128`、Flyway V15、历史对账和 SSE。记录切换的唯一时间及旧项目和卷位置。
3. 恢复新业务受理前完成跨租户拒绝、旧任务读取、业务结果证据和基本监控检查。观测模型付费计数、错误率、消息积压和审批幂等。旧卷与同批备份保留至维护期。

## 回滚

- 任一镜像身份、迁移、权限、SSE、模型额度或恢复核对失败时暂停放量，关停新项目受理和消费，保留日志和卷。
- 若切换后尚无新增写入，可在核对旧卷仍属于原实例之后恢复旧项目。需要冷备回放时，用切换前同批五卷和 `v1.0.0-r13fix` 的配套镜像、配置在另一个新项目恢复，逐项检查 Flyway、MySQL、MinIO、Milvus、Broker、Jaeger 和原入口。
- 若新项目已经接受写入，冻结两侧的写入，先对账业务单据、幂等键、任务及消息再确定如何迁回，避免丢失切换后的记录。旧服务与原端口恢复之前保留新旧两套状态。不要让旧应用直接打开新项目已迁移卷。

### Milvus 退出 134 时的处置

保存 Milvus 日志、退出状态与数据卷。历史演练中退出码 134、无 OOM，同卷重启后仍可检索。恢复时使用同一版本和同一待验证卷，复核健康探针、集合维度与向量条数、授权和退役过滤、MinIO 原件 SHA-256。通过后再开放入库消费。若校验失败，从同批备份在另一个隔离项目恢复对照，保留异常卷排障。 [已知限制](../KNOWN-LIMITATIONS.md)
