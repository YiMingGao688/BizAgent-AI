# BizAgent AI V1.0

面向模拟电商团队的经营工作台。运营可以查询订单与库存、联查企业制度和供应商交期，并生成可复核的补货建议。通过人工确认和主管审批后，Java 服务在 MySQL 中创建模拟待到货单。页面上交付的经营数字、知识页码和回执均来自经过核验的数据。

## 启动

在项目根目录使用 Docker Compose 和 Node.js 24。完整演示使用隔离数据库及模拟资料，默认模型为 `CONTROLLED`、向量为 `TEST_128`，不需要供应商凭据。

```powershell
node scripts/init-compose.mjs bizagent-final v1.0.0-r13fix 18080 28086
$compose = @('-p','bizagent-final','--env-file','local-data/compose/bizagent-final/release.env','-f','deploy/compose.yaml','-f','deploy/compose.full.yaml')
docker compose @compose build backend web minio
docker compose @compose up --no-build -d --wait --wait-timeout 240
node scripts/verify-release.mjs http://127.0.0.1:18080 local-data/compose/bizagent-final/release.env demo
```

初始化凭据只运行一次。已有本机实例复用自己的 `release.env`。打开 `http://127.0.0.1:18080`，Jaeger 位于 `http://127.0.0.1:28086`。移除 `-f deploy/compose.full.yaml` 后按 [部署指南](docs/deploy/DEPLOYMENT.md) 启动轻量实例。需要公网访问时，由部署者另外配置域名、TLS 和真实账号。

| 演示账号 | 用途 |
| --- | --- |
| `atlas.ops` | 星河旗舰店台账、多轮经营问答、确认提交补货草案 |
| `atlas.supervisor` | 审批、模拟执行回执、业务审计 |
| `atlas.admin` | 星河租户账号与授权、知识中心、模型治理 |
| `atlas.support` | 客服授权范围及受限订单字段 |
| `boreal.ops`、`boreal.admin` | 远山租户及跨租户隔离演示 |
| `shared.ops` | 有权访问两个租户，手动选定店铺 |

演示口令由 `init-compose.mjs` 随机生成，保存在当前项目的私有 `release.env` 中，键名为 `BIZAGENT_SEED_PASSWORD`。只在隔离实例使用这些账号。重复演示可读取已验收的回执。

## 架构

```mermaid
flowchart LR
  User[浏览器 Vue 3] --> Gate[Nginx 同源入口]
  Gate --> App[Spring Boot 模块化单体]
  App --> IAM[Session IAM 权限复核]
  App --> AI[HarnessAgent 与证据校验]
  IAM --> SQL[(MySQL)]
  AI --> Biz[只读经营查询]
  Biz --> SQL
  AI --> KB[企业知识检索]
  KB --> Vector[(Milvus)]
  KB --> SQL
  KB --> S3[(MinIO)]
  KB --> MQ[RocketMQ 入库队列]
  AI --> Supplier[独立只读供应商 MCP]
  App --> Approval[人工审批与本地事务]
  Approval --> SQL
  App --> Trace[OpenTelemetry → Jaeger]
```

Java 21、Spring Boot 4.1.3、Spring Security、MyBatis-Plus 3.5.18、Flyway 12.4.0、MySQL 8.4.13、AgentScope Java 2.0.5。前端使用 Vue 3、TypeScript、Pinia、Tailwind CSS 4、shadcn-vue 和 ECharts 6。完整演示运行 MinIO、Milvus 2.6.27、RocketMQ 5.5.0、独立 MCP Server 及 OpenTelemetry/Jaeger。支持 DeepSeek 与 Qwen 的分开预算，默认 FIXED 路由及 DENSE 检索。

```text
backend/     Maven 父工程、bootstrap、common、iam、business、agent、knowledge、execution
frontend/    Vue 页面、复用组件、生产构建与 Nginx 配置
deploy/      轻量和完整 Compose、组件配置及历史单组件编排
scripts/     凭据初始化、演示复测、评估、备份恢复和本地开发
docs/        PRD、架构、数据模型、部署、评估、截图和学习说明
poc/         保留的两个独立兼容性验证工程
.github/     默认离线模型测试和 Docker 构建的 CI 工作流
```

## 验收与学习

- [交接文档：当前状态、账号、常用命令与遗留债务](docs/HANDOVER.md)
- [最终验收、五条演示、性能与已知限制](docs/eval/FINAL-ACCEPTANCE.md)
- [Compose 部署、配置、备份恢复及开发命令](docs/deploy/DEPLOYMENT.md)
- [PRD](docs/01-PRD.md) · [系统架构与核心调用链](docs/02-ARCHITECTURE.md) · [数据模型 ER 图](docs/design/data-model.md)
- [AgentScope 源码导读](docs/learning/02-AGENTSCOPE-BASICS.md) · [技术版本核验](docs/03-TECH-STACK.md) · [进度](docs/PROGRESS.md) · [决策](docs/DECISIONS.md)
