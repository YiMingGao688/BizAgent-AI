# Compose 部署与恢复

## Linux 部署与本机入口

使用支持 Compose 插件、BuildKit 的 Docker Engine，启动脚本使用 Node 24。Linux 镜像在本机 Docker Desktop 的 WSL 2 验证。完整方案优先为 Docker 提供约 8 GiB，以便同时构建和运行中间件。内存紧张时先运行轻量方案并按序构建。容量规划参考 [最终实测](../eval/FINAL-ACCEPTANCE.md)。

受控演示请先核对本地镜像 ID 和基础设施固定摘要，已有受控镜像归档可离线导入。示例使用空卷新项目，端口为 18182 和 28182。Docker 地址池耗尽时，用本机 Compose 叠加配置分配两个经过冲突验证的独立网段。正式切换使用已验收的镜像版本。 [受控镜像清单](FINAL-RC.md) · [正式升级与回滚](CONTROLLED-UPGRADE.md)

```bash
node scripts/init-compose.mjs bizagent-v1-control-demo v1.0.0-rc20261203 18182 28182
compose=(docker compose --parallel 1 -p bizagent-v1-control-demo --env-file local-data/compose/bizagent-v1-control-demo/release.env -f deploy/compose.yaml -f deploy/compose.full.yaml)
"${compose[@]}" config --quiet
"${compose[@]}" up --no-build --pull never -d --wait --wait-timeout 240
"${compose[@]}" ps --all
```

| 方案 | 服务 | 用途 |
| --- | --- | --- |
| `deploy/compose.yaml` | Nginx、后端、MySQL | 经营台账、IAM、可控模型经营问答，适用低资源 CI 或轻量演示。知识入库停用。 |
| 叠加 `deploy/compose.full.yaml` | 上述服务加 MinIO、Milvus（嵌入式 etcd）、RocketMQ NameServer 及 Broker/Proxy、独立 MCP、Jaeger | 完整演示知识入库、RAG、供应商联查和追踪。`mq-topics` 以 Broker 已注册且 NameServer 返回两个主题路由为完成条件，不满足时重试并以非 0 退出；`state-permissions` 只准备卷权限。二者成功后退出。 |
| 再叠加 `deploy/compose.real.yaml` | 同完整方案，单独的 Compose 项目和五个独立数据卷 | 历史实验配置。两个供应商额度默认各为 0，受控发布只用前两份 Compose。 |

现有正式入口使用 `http://127.0.0.1:18080`，Jaeger 独立本机诊断端口为 `28086`，保留 72 小时的 Badger span。演示使用独立端口。仅 Web 和 Jaeger 映射到回环地址。数据库、向量、对象、MQ 和 MCP 端口均在 Compose 网络内。MinIO 使用固定 Git 提交和源码归档校验构建，镜像附 AGPL-3.0 许可。对外分发按许可提供源代码及声明。 [Compose 启动顺序](https://docs.docker.com/compose/how-tos/startup-order/) · [Jaeger Badger 配置](https://github.com/jaegertracing/jaeger/blob/v2.16.0/cmd/jaeger/config-badger.yaml) · [MinIO 上游提交](https://github.com/minio/minio/tree/9e49d5e7a648f00e26f2246f4dc28e6b07f8c84a)

| 参数 | 作用 |
| --- | --- |
| `BIZAGENT_RELEASE` | 镜像发布标识。后端、Nginx 响应头和 Vue 构建均绑定该值。发布新构建时分配新的标识。 |
| `BIZAGENT_WEB_PORT`、`BIZAGENT_JAEGER_PORT` | 两个本机端口，部署多套隔离环境时分别分配。 |
| `BIZAGENT_DB_PASSWORD`、`BIZAGENT_DB_ROOT_PASSWORD` | 隔离实例的 MySQL 应用用户和数据库管理员口令。仅应用用户提供给后端。 |
| `BIZAGENT_SEED_PASSWORD` | 首次初始化模拟账号的随机口令。部署恢复时使用原数据库对应口令。 |
| `BIZAGENT_MINIO_USER`、`BIZAGENT_MINIO_PASSWORD`、`BIZAGENT_MCP_SUPPLIER_TOKEN` | 私有对象存储及 MCP 连接凭据。MCP 容器只收到 MCP 专用令牌。 |
| `BIZAGENT_COOKIE_SECURE` | 本机 HTTP 保持 `false`。启用受信任的外层 HTTPS 后设为 `true`，并复验登录、CSRF 和 SSE。 |

应从当前授权的秘密存储提供服务口令。部署脚本生成的文件设为仅当前用户可读写（支持 POSIX 权限时），路径在 Git 忽略目录。避免复制 `docker compose config` 的完整输出，其中含展开后的敏感配置。保留独立受保护的诊断访问。需要域名时可在回环入口前加已获授权的 TLS 终止代理，继续保留浏览器单一 Origin，并沿用本文件的 SSE 设置。

Nginx 通过 Docker DNS 查找唯一后端。SSE 转发关闭缓冲、缓存和压缩，读取超时 75 秒，应用空闲时每 5 秒发送注释心跳。普通 API 上游通信错误给出 JSON `503`。SPA 入口使用 `no-store`，带构建哈希的资源使用长期缓存。上传正文上限由 Nginx 和应用共同执行。

## 独立真实模型验收实例

付费专项已结案。本节仅说明历史配置边界。真实 Compose 使用独立项目、端口和五个数据卷。旧版真实叠加配置保留 `qwen-plus` 和 `text-embedding-v4`，Qwen4-Max 验收当时通过专用隔离配置。真实向量集合 `bizagent_kb_qwen3_v4_1024` 与演示集合 `bizagent_kb_test_128` 独立。历史配置中的供应商密钥未纳入归档，两个请求额度缺省为零。 [真实验收](../eval/QWEN4-EXPERIMENT.md)

## 冷备份、隔离恢复与验证

备份前停止对应项目，在应用、Broker、MySQL、MinIO、Milvus、Jaeger 都停止时保存卷。RocketMQ 容器转发停止信号到实际 JVM，计划停机保留 Compose 配置的退出时间。备份跳过临时缓存，完整方案包含 `mysql-data`、`documents`、`vectors`、`broker-data` 和 `traces`。脚本校验 Compose 项目标记、卷名和每个归档的 SHA-256。备份目录位于 `local-data/compose-backups/`，需要与本机磁盘分开保存。凭据由原部署单独备份。

```bash
"${compose[@]}" stop
node scripts/compose-state.mjs backup bizagent-final snapshot-20261129
node scripts/compose-state.mjs restore bizagent-restore snapshot-20261129
```

恢复目标必须是全新 Compose 项目。为目标创建受保护的 `release.env`，沿用备份所属实例的凭据、发布标识及服务版本，调整本机 Web 和 Jaeger 端口，例如 `18082`、`28088`。使用相同配置组合启动目标，通过同源入口验证登录、工作台、历史、原文 SHA-256、检索以及已有回执。Jaeger 通过历史 trace ID 验证跨度。主实例重新启动后继续提供同一地址。单机卷支持持久化和冷备份，容器重启仍有短暂中断，恢复时间受数据大小影响。

## 常用验证与开发

```powershell
mvn -B -f backend/pom.xml verify
npm --prefix frontend ci
npm --prefix frontend test
npm --prefix frontend run typecheck
npm --prefix frontend run build
node scripts/verify-release.mjs http://127.0.0.1:18182 local-data/compose/bizagent-v1-control-demo/release.env smoke
node scripts/verify-release.mjs http://127.0.0.1:18182 local-data/compose/bizagent-v1-control-demo/release.env benchmark
```

`smoke` 会短时修改并恢复两个模拟主体的授权，只对隔离实例执行。`demo` 复用当前实例中的演示知识库及已保存的补货回执，只读复验时使用 `readback` 并传入先前的演示证据文件。Windows 原生开发流程由 `scripts/start-local-dev.ps1` 提供，也可通过本节上方的独立 Compose 实例验收真实模型。各服务端点、测试链路与历史样本见 [真实调用记录](../eval/MCP-OBSERVABILITY.md)。

冻结的 RAG 评估资料应导入独立评估实例，或在评估结束后将该资料库设为仅管理员可见。此安排避免干扰运营演示的制度召回。评估脚本和数据生成方式见 [RAG 评估目录](../eval/README.md)。为复核心跳，可短时暂停隔离实例的 Milvus，使用 `verify-release.mjs … heartbeat` 并在任务结束后恢复 Milvus。

CI 默认进行 Maven 回归、前端类型检查、前端生产构建、容器构建及真实 MySQL 的同源端到端验证。手动触发可选择完整中间件集成；Windows 专属的旧库和旧 Broker 用例在配置隔离数据库及相应服务后运行。

## 升级已运行实例

正式升级须待授权进入维护窗。先停旧项目并做同批五卷冷备，在新项目恢复镜像和数据，再切换原入口。迁移失败或已接受新写入时按回滚方案处理。当前生产与候选均核对为 Flyway V15。 [受控升级操作方案](CONTROLLED-UPGRADE.md)

## 真实 MQ 集成测试的前置条件

6 项 `KnowledgeRocketMqIntegrationTest` 需要本机真实中间件：`deploy/knowledge-mq` 的 Broker（`127.0.0.1:28081`）、`deploy/knowledge` 的 MinIO（`19000`）与 Milvus（`29530`），并在 Milvus 中预建 `bizagent_r11_mq` 数据库；数据库使用 `bizagent_kb_mq_test`。以 `BIZAGENT_MQ_TEST=true` 启用，凭据变量与数据库测试相同，MinIO 使用 `BIZAGENT_MINIO_USER`、`BIZAGENT_MINIO_PASSWORD`。旧拓扑 `bizagent-knowledge` 的历史数据卷在多次非正常停机后可能无法启动 Milvus（`etcdserver: leader changed`），可用一个干净的临时 Milvus 实例替代，不影响测试结论。
