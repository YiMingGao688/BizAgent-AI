# BizAgent AI 技术基线与 POC 验证计划

**架构评审通过后更新** · 2026-11-27 · 记录至 POC-02

依据已复审的 PRD、设计规范与已通过评审的系统架构。第二阶段使用官方文档、发布记录、固定标签源码、Maven Central POM 和 npm 元数据核实发布信息。第三阶段记录 POC-01 实测与 POC-02 可控模型实测。表内 PASS 限于对应运行证据，「待验证」表示 NOT_TESTED。 [PRD v1.0](01-PRD.md) · [设计规范](design/DESIGN-SYSTEM.md) · [系统架构](02-ARCHITECTURE.md) · [POC-01](poc/POC-01-REPORT.md) · [POC-02](poc/POC-02-REPORT.md)

## 1. 证据口径与重点发现

- **Spring Boot 与 Jackson**。Spring Boot 4.1.3 已发布，其官方 Java 范围覆盖 JDK 21。该版本 BOM 管理 Jackson 3.1.8、Jackson 2.21.8、Spring Security 7.1.3、Flyway 12.4.0、Connector/J 26.10.0 和 OpenTelemetry 1.62.0。Boot 4.1 默认 JSON 映射为 Jackson 3。AgentScope Core 2.0.5 的发布 POM 声明 Jackson 2 的 databind 2.21.1 和 Reactor Core 3.8.2。POC-02 在同一依赖树和运行时核对了两代映射边界与生效版本。 [Spring Boot 发布公告](https://spring.io/blog/2026/11/20/spring-boot-4-1-3-available-now/) · [系统要求](https://docs.spring.io/spring-boot/4.1/system-requirements.html) · [JSON 文档](https://docs.spring.io/spring-boot/4.1/reference/features/json.html) · [Boot BOM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-dependencies/4.1.3/spring-boot-dependencies-4.1.3.pom) · [AgentScope Core POM](https://repo.maven.apache.org/maven2/io/agentscope/agentscope-core/2.0.5/agentscope-core-2.0.5.pom)
- **Flyway 与 MySQL**。社区版使用 org.flywaydb 下的 flyway-core 和 flyway-mysql。12.4.0 插件和独立 Connector/J 发布坐标已查证。Redgate 的 MySQL 驱动页所列验证版本包含 8.0 和 9.4，MySQL 8.4 LTS 与本项目的驱动、插件和 Boot 组合须单测。 [Flyway 驱动文档](https://documentation.red-gate.com/flyway/reference/database-driver-reference/mysql) · [Flyway MySQL POM](https://repo.maven.apache.org/maven2/org/flywaydb/flyway-mysql/12.4.0/flyway-mysql-12.4.0.pom)
- **RocketMQ**。第十一轮使用可拉取的官方 Broker 5.5.0 镜像和官方 Java SDK 5.2.1，在 Spring Boot 4.1.3 中实际收发。历史候选 v5 Spring Starter 2.3.6 的父 POM 声明 Spring Boot 2.7.18、Spring Framework 5.3.27 及 Jackson 2.16.1，其 Boot 4 自动装配兼容性保持待验证。 [官方 SDK](https://github.com/apache/rocketmq-clients/releases/tag/java-5.2.1) · [Starter 父 POM](https://repo.maven.apache.org/maven2/org/apache/rocketmq/rocketmq-v5-client-spring-boot-parent/2.3.6/rocketmq-v5-client-spring-boot-parent-2.3.6.pom) · [项目实测](eval/KNOWLEDGE-MQ.md)
- **MinIO**。官方社区仓库已归档，仓库列出 AGPL-3.0 许可，README 说明改为源码分发。选取已公布的发布标签作为复现输入候选，评审核定源码提交、合法镜像来源、适用许可及安全维护安排。历史发布标签的存在只证明源码输入可定位。 [MinIO 上游仓库](https://github.com/minio/minio#source-only-distribution) · [候选标签](https://github.com/minio/minio/releases/tag/RELEASE.2025-10-15T17-29-55Z) · [许可文件](https://github.com/minio/minio/blob/master/LICENSE)
- **Milvus**。v2.6 系列官方 Standalone 示例支持同容器嵌入 etcd，官方硬件文档给出 Docker VM 至少 8 GB 初始内存。v2.6.27 源码中的嵌入式脚本仍引用 v2.6.26 镜像。版本验收以实际 digest 和启动后服务版本为准。应用文档 MinIO 与 Milvus 内部存储分别验证。 [v2.6 硬件要求](https://milvus.io/docs/v2.6.x/prerequisite-docker.md) · [Standalone 文档](https://milvus.io/docs/v2.6.x/install_standalone-docker.md) · [v2.6.27 标签的示例脚本](https://github.com/milvus-io/milvus/blob/v2.6.27/scripts/standalone_embed.sh)

## 2. 候选版本矩阵

精确版本只作 POC 候选。已明确大版本、尚需设备或服务商信息的组件在候选列标明待锁定项。每项实际结论需附解析或锁定记录、环境、关键操作结果和回归证据。

### 2.1 Java、持久化和身份

| 技术 | 候选版本 | 官方依据及链接 | 所属阶段 | 兼容性风险 | POC 验证步骤 | 通过标准 | 当前验证状态 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Java LTS | Java 21，选定发行商后锁补丁与构建号 | [OpenJDK 21](https://openjdk.org/projects/jdk/21/) · [LTS 支持路线](https://www.oracle.com/java/technologies/java-se-support-roadmap.html) | MVP 0.1，全部阶段 | Windows JDK、CI 与运行镜像可能构建号不同 | POC-01 记录发行商、架构和版本，按 Java 21 编译并启动 | 版本一致可复现，最小 JVM 和应用测试通过 | **PASS** · Temurin 21.0.12.1+1，release 21 编译与运行 |
| Maven | 3.9.x，补丁锁定待定 | [Apache Maven 下载](https://maven.apache.org/download.cgi) · [Boot 系统要求](https://docs.spring.io/spring-boot/4.1/system-requirements.html) | MVP 0.1 | BOM 优先级、插件及多模块依赖 | POC-01 保存 effective POM 和依赖树，检查模块引用 | 单一启动产物，允许依赖可证且无环 | **PASS** · 3.9.12，解析、编译和打包。正式多模块待验证 |
| Spring Boot 和 MVC | 4.1.3，候选 spring-boot-starter-webmvc 4.1.3 | [发布公告](https://spring.io/blog/2026/11/20/spring-boot-4-1-3-available-now/) · [Web MVC Starter POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-starter-webmvc/4.1.3/spring-boot-starter-webmvc-4.1.3.pom) | MVP 0.1，0.2 加 SSE | Spring 7、Jakarta、自动配置和阻塞调用资源 | POC-01/04 在 Java 21 启动并验证 MVC、异常响应和异步事件 | 最小路由、生命周期、流终结通过，未出现类加载冲突 | **PASS** · 4.1.3，实际 Tomcat 和 REST JSON。SSE 待验证 |
| Spring Security | 7.1.3，随 Boot 4.1.3 BOM | [安全模块 POM](https://repo.maven.apache.org/maven2/org/springframework/security/spring-security-core/7.1.3/spring-security-core-7.1.3.pom) · [Security 参考文档](https://docs.spring.io/spring-security/reference/) | MVP 0.1，0.2 增加 SSE | Cookie、CSRF、会话失效及异步授权 | POC-01/04 登录后验证权限、撤权、写请求及 SSE 重连 | 合法访问通过，跨租户、未认证、无有效 CSRF 的写请求及撤权交付被拒 | **PASS** · 7.1.3，Session、CSRF、禁用账号。SSE 撤权待验证 |
| Jackson 2/3 | Boot BOM 2.21.8 / 3.1.8，AgentScope 声明 2.21.1 | [Boot BOM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-dependencies/4.1.3/spring-boot-dependencies-4.1.3.pom) · [AgentScope Core POM](https://repo.maven.apache.org/maven2/io/agentscope/agentscope-core/2.0.5/agentscope-core-2.0.5.pom) | MVP 0.1 起，0.2 重点 | 两套包名、共享注解、序列化配置及 Schema 生成，SDK 可能另带版本 | POC-01/02/04 记录 com.fasterxml 与 tools.jackson 依赖来源。验证日期、数值、枚举及不合法 JSON 的 HTTP、工具和 SSE 往返 | 实际生效版本与映射器清楚，契约用例通过。无 NoSuchMethodError、类型转换或安全校验退化 | **PASS** · POC-02 实测 Jackson 2.21.8 和 3.1.8 共存，工具参数、结构化结果、事件转换与 MVC 往返。供应商真实事件待验证 |
| MyBatis-Plus Boot 4 Starter | com.baomidou:mybatis-plus-spring-boot4-starter:3.5.18 | [官方安装文档](https://baomidou.com/getting-started/install/) · [Starter POM](https://repo.maven.apache.org/maven2/com/baomidou/mybatis-plus-spring-boot4-starter/3.5.18/mybatis-plus-spring-boot4-starter-3.5.18.pom) | MVP 0.1 | 发布 POM 引用 Boot 4.1.0，4.1.3 下的自动装配、MyBatis 和插件仍需确认 | POC-01 扫描 Mapper，验证参数绑定、XML、关联及汇总查询与受租户和店铺约束的读写 | 可对账且跨范围结果为零，重复和缺失条件无漏过滤 | **PASS** · 3.5.18，BaseMapper 读写、XML 联查聚合与范围过滤 |
| MySQL 和 Connector/J | MySQL 8.4 LTS，服务器候选 8.4.13，驱动 com.mysql:mysql-connector-j:26.10.0 | [MySQL 8.4 发布记录](https://dev.mysql.com/doc/relnotes/mysql/8.4/en/) · [Connector/J POM](https://repo.maven.apache.org/maven2/com/mysql/mysql-connector-j/26.10.0/mysql-connector-j-26.10.0.pom) | MVP 0.1，1.0 验证事务 | Windows 镜像、时区、锁等待、隔离和连接池时限 | POC-01/05 验证版本、编码、时区、参数查询、同键并发和回滚 | 读写正确，业务事实与事务状态一致，时区及两期样例正确 | **PASS** · 8.4.13、Connector/J 26.10.0，独立回环实例、读写与基础回滚。完整事务与性能待验证 |
| Flyway | Boot Starter 4.1.3，org.flywaydb:flyway-core 和 flyway-mysql 12.4.0 | [Boot Flyway Starter POM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-starter-flyway/4.1.3/spring-boot-starter-flyway-4.1.3.pom) · [MySQL 插件 POM](https://repo.maven.apache.org/maven2/org/flywaydb/flyway-mysql/12.4.0/flyway-mysql-12.4.0.pom) · [Redgate 文档](https://documentation.red-gate.com/flyway/reference/database-driver-reference/mysql) | MVP 0.1 | MySQL 插件识别、迁移账号权限及 Boot 自动配置 | POC-01 用一次性测试库验证最小迁移、重启和修改校验和的否定样例 | 首次正常、相同版本重启不重复迁移、被修改的迁移被拒 | **PASS** · 12.4.0 与 MySQL 8.4.13，V1、重复启动和校验和负例 |
| JUnit | JUnit Jupiter 6.0.3，由 Boot test Starter 管理 | [POC-01 实际依赖树](../poc/poc-01-java-baseline/evidence/dependency-tree.txt) | POC-01 / MVP 0.1 | 测试引擎发现及 JDK 的测试代理行为 | 实际运行独立 MySQL 与真实 HTTP 的 JUnit 用例 | 8 个测试全部通过，0 失败、0 错误、0 跳过 | **PASS** · 6.0.3 |

### 2.2 Agent、协议、模型和知识

| 技术 | 候选版本 | 官方依据及链接 | 所属阶段 | 兼容性风险 | POC 验证步骤 | 通过标准 | 当前验证状态 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| AgentScope Java 与 HarnessAgent | 2.0.5，POC-02 直接固定 io.agentscope:agentscope-harness 与 agentscope-extensions-model-dashscope，agentscope-bom 备选 | [v2.0.5 发布](https://github.com/agentscope-ai/agentscope-java/releases/tag/v2.0.5) · [BOM POM](https://repo.maven.apache.org/maven2/io/agentscope/agentscope-bom/2.0.5/agentscope-bom-2.0.5.pom) · [Harness POM](https://repo.maven.apache.org/maven2/io/agentscope/agentscope-harness/2.0.5/agentscope-harness-2.0.5.pom) | MVP 0.2 | 默认工具、持久状态、Reactor 和结构化输出 | POC-02 验证第 3 节 API、单会话生命周期、并发隔离、配置后实际工具调用与事件终止 | 源码、依赖与真实运行一致，A11 无越权工具，后台无旧状态回灌 | **PASS（可控模型）** · 2.0.5 Harness、三层白名单、并发隔离及生命周期。预置工作区反例和使用条件见 POC-02 |
| Tool Calling 与 JSON Schema | AgentScope 2.0.5。应用文档协议候选 JSON Schema 2020-12，模型侧支持子集实测 | [v2.0.5 结构化变更](https://github.com/agentscope-ai/agentscope-java/releases/tag/v2.0.5) · [JSON Schema 2020-12](https://json-schema.org/draft/2020-12) | MVP 0.2，1.0 审批组件 | 模型服务差异、未声明属性及默认 strict 行为 | POC-02/04 回放合法工具、额外字段、伪造引用、非法图表参数和未注册动作 | 后端独立校验完整，非法动作和引用为零，合法结果可安全渲染 | **PASS（POC-02 范围）** · SDK 工具 Schema 和应用独立验证；真实模型子集和页面渲染待验证 |
| Qwen 对话模型 | 百炼 qwen-plus 候选。DashScope 模型适配 2.0.5，记录实际服务标识 | [标签版本示例](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.5/README.md#hello-agentscope) · [DashScope 扩展 POM](https://repo.maven.apache.org/maven2/io/agentscope/agentscope-extensions-model-dashscope/2.0.5/agentscope-extensions-model-dashscope-2.0.5.pom) | MVP 0.2 | 区域、额度、别名、工具和流式用量差异 | POC-02 在获准额度内完成一次真实只读调用并保存脱敏事件 | 完成一次受控工具调用、可信结构化结果和用量缺失降级 | 适配器 2.0.5 离线构造 **PASS** · 真实 Qwen **BLOCKED**，本轮模型、区域和额度未获确认 |
| DeepSeek 与路由 | deepseek-flash。AgentScope OpenAI 兼容扩展 2.0.5 | [DeepSeek 官方 API](https://api-docs.deepseek.com/) · [Tool Calls 文档](https://api-docs.deepseek.com/guides/tool_calls/) · [适配器 POM](https://repo.maven.apache.org/maven2/io/agentscope/agentscope-extensions-model-openai/2.0.5/agentscope-extensions-model-openai-2.0.5.pom) | MVP 0.2 单模型联调，P1 路由 | 模型别名、兼容端点、Schema 与工具行为 | 以生产构建验证一次库存问答及额度耗尽。P1 验证两模型实际路由、429、超时及非法结构化结果 | 记录真实模型、状态和用量，结果与业务事实一致。动态路由须按预算切换或降级，禁止重放业务写入 | 单模型库存链路 **PASS**。运行包确认 Jackson 2.21.8 / 3.1.8，真实请求回执与结果见 [第四轮进度](PROGRESS.md#第四轮交付与验证)。动态路由待验证 |
| Qwen3-Embedding | 百炼 text-embedding-v4，候选固定 1024 维。保留 Qwen3-Embedding 模型基线 | [Qwen3-Embedding 模型系列](https://github.com/QwenLM/Qwen3-Embedding) · [text-embedding-v4 模型说明](https://www.alibabacloud.com/help/en/model-studio/text-embedding-v4) · [同步 API](https://www.alibabacloud.com/help/en/model-studio/text-embedding-synchronous-api) | MVP 0.2 | 账号区域、维度、索引版本与别名变化 | POC-03 记录模型 ID 和输入输出形状，测相同查询与文档配置、维度不符和限流 | 嵌入和查询维度一致，样例召回可复现，错误不会激活异常索引 | 待验证 |
| Qwen3-Reranker | 百炼 qwen3-rerank，区域/额度待确认 | [Qwen3-Reranker 模型卡](https://huggingface.co/Qwen/Qwen3-Reranker-0.6B) · [官方 Rerank API](https://docs.modelstudio.console.alibabacloud.com/en/model-studio/text-rerank-api) | P1 | 候选文本裁剪、服务可达性、分值与召回一致性 | POC-07 对同一授权候选比对重排前后，保留 Recall@5、首位及错版本结果 | 达到 PRD 第 12.5 节与 KB-03，越权及错版本引用为零 | 待验证 |
| Milvus 及 Java SDK | 服务器 2.6.27 候选，Java SDK 2.6.28 | [服务端发布记录](https://github.com/milvus-io/milvus/releases/tag/v2.6.27) · [Java SDK POM](https://repo.maven.apache.org/maven2/io/milvus/milvus-sdk-java/2.6.28/milvus-sdk-java-2.6.28.pom) · [前置条件](https://milvus.io/docs/v2.6.x/prerequisite-docker.md) | MVP 0.2，P1 混合检索 | 服务与 SDK 匹配，gRPC/Netty，前置 ACL，资源和数据目录稳定性 | POC-03 在实际候选上测健康、索引重建、带版本的租户过滤和空授权查询 | 两租户同号候选隔离，重启可查，失败和旧版本不可检索，16 GB 场景可运行 | 待验证 |
| Apache Tika | 4.2.0，tika-parser-pdf-module | [PDF 模块 POM](https://repo.maven.apache.org/maven2/org/apache/tika/tika-parser-pdf-module/4.2.0/tika-parser-pdf-module-4.2.0.pom) · [该版本页边界源码](https://github.com/apache/tika/blob/4.2.0/tika-parsers/tika-parsers-standard/tika-parsers-standard-modules/tika-parser-pdf-module/src/main/java/org/apache/tika/parser/pdf/AbstractPDF2XHTML.java#L327) | MVP 0.2 | XHTML 页边界与真实物理页，空页、加密及扫描件 | POC-03 用有页首、空白页和重复条款的文本 PDF 验证页号，并校验 10 MiB/30 页和异常样本 | 各引用锚点打开正确物理页，失败版本有原因且不参与召回 | 待验证 |
| MinIO 服务端与 Java SDK | 社区源码标签 RELEASE.2025-10-15T17-29-55Z 为候选，镜像来源待评审。io.minio:minio:9.0.4 | [发布标签](https://github.com/minio/minio/releases/tag/RELEASE.2025-10-15T17-29-55Z) · [分发与许可](https://github.com/minio/minio#source-only-distribution) · [Java SDK POM](https://repo.maven.apache.org/maven2/io/minio/minio/9.0.4/minio-9.0.4.pom) | MVP 0.2 | 可维护镜像、许可、源码构建可复现、SDK 依赖 | POC-03 固定合法来源与 digest，验证启动、摘要一致的写读、授权查看与停用 | 两次按同一版本与配置复现，原件校验一致，越权请求被拒 | 待验证 |
| MCP | AgentScope Java 2.0.5 · MCP Java SDK 0.17.2 · Streamable HTTP `2025-06-18` | [固定标签客户端](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.5/agentscope-core/src/main/java/io/agentscope/core/tool/mcp/McpClientBuilder.java) · [官方协议](https://modelcontextprotocol.io/specification/2025-06-18/basic/transports) | P1 | 协议版本、服务端权限、工具扩散和回执污染 | 第十二轮独立供应商服务实测握手、发现、授权调用、超时和关闭 | 未授权和未知调用拒绝，关联本轮可验证证据 | 本机通过，其他协议及远程部署待验证。 [项目实测](eval/MCP-OBSERVABILITY.md) |

### 2.3 消息、缓存与观测

| 技术 | 候选版本 | 官方依据及链接 | 所属阶段 | 兼容性风险 | POC 验证步骤 | 通过标准 | 当前验证状态 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Redis 与 Redisson | Redis 8.10.3，org.redisson:redisson:4.8.0 | [Redis 发布](https://github.com/redis/redis/releases/tag/8.10.3) · [Redisson 发布](https://github.com/redisson/redisson/releases/tag/redisson-4.8.0) · [客户端 POM](https://repo.maven.apache.org/maven2/org/redisson/redisson/4.8.0/redisson-4.8.0.pom) | P1 | Netty、序列化、TTL 与权限时效 | POC-06 测试连接、短缓存/限流、断连和撤权命中 | 仅用于限定用途，撤权无旧数据，连接失效不破坏核心一致性 | 待验证 |
| RocketMQ 5 与 Java SDK | Broker 5.5.0，`org.apache.rocketmq:rocketmq-client-java:5.2.1` | [官方镜像](https://hub.docker.com/r/apache/rocketmq/tags) · [SDK 发布](https://github.com/apache/rocketmq-clients/releases/tag/java-5.2.1) | P1 | Windows Proxy 地址与端口、消息重投、非受检 gRPC 异常 | 按第十一轮知识入库回归，实测重复、故障、恢复 | 消费能恢复，同一文档版本只发布一次，失败可定位 | Boot 4.1.3、Java 21、本机 Broker 收发通过，其他部署形态和历史 Starter 待验证。 [项目实测](eval/KNOWLEDGE-MQ.md) |
| OpenTelemetry | SDK 1.62.0 与 OTLP/HTTP · Jaeger 2.16.0 | [Java BOM POM](https://repo.maven.apache.org/maven2/io/opentelemetry/opentelemetry-bom/1.62.0/opentelemetry-bom-1.62.0.pom) · [Jaeger 部署](https://www.jaegertracing.io/docs/2.16/getting-started/) | P1 | 上下文传播、脱敏和导出阻塞 | 第十二轮串接 HTTP、MCP、模型、MQ、SSE、审批，注入接收端不可用 | 跨任务可关联，敏感数据不导出，业务功能继续运行 | Java 21、Boot 4.1.3 和本地 Jaeger 实测通过，生产观测部署待验证 |
| Langfuse | v3.227.1 作自托管版本参考，实际接入形态待评审 | [官方发布](https://github.com/langfuse/langfuse/releases/tag/v3.227.1) · [OTel 接入](https://langfuse.com/integrations/native/opentelemetry) · [自托管依赖](https://langfuse.com/self-hosting/deployment/docker-compose) | P1 | 自托管涉及 PostgreSQL、ClickHouse 等资源与额外依赖，外部端点涉及权限及出站 | POC-07 仅对批准的端点，验证脱敏的模型、检索、用量和评测关联 | 一次成功与一次证据不足样例能按标识追踪。详细业务数据、提示词原文及凭据不外送 | 待验证 |
| Prometheus 与 Grafana | Prometheus 3.16.0，Grafana 13.3.2，按场景运行 | [Prometheus 官方发布](https://github.com/prometheus/prometheus/releases/tag/v3.16.0) · [Grafana 官方发布](https://github.com/grafana/grafana/releases/tag/v13.3.2) | P1 | 指标标签、基数和资源占用 | POC-07 验证请求、模型延迟和任务错误三类指标，检查标签和采集故障 | 已知失败可定位，指标无敏感字段，采集故障不影响业务成功结果 | 待验证 |

### 2.4 前端、构建与运行环境

候选 npm 版本来自官方 registry，peer 条件只作为构建 POC 的输入。Node.js、Vue 插件和构建工具在同一 Windows 环境验证。

| 技术 | 候选版本 | 官方依据及链接 | 所属阶段 | 兼容性风险 | POC 验证步骤 | 通过标准 | 当前验证状态 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Node.js | 24 LTS，记录补丁与构建 | [官方版本计划](https://nodejs.org/en/about/previous-releases) · [Vite 包元数据](https://registry.npmjs.org/vite/8.4.0) | MVP 0.1 | Node 引擎及 Windows 原生构建依赖 | POC-04 固定 Node 和包管理器，记录版本与依赖锁定结果 | 新目录可按同一锁定版本启动开发与生产构建 | 待验证 |
| Vue 与 TypeScript | Vue 3.5.46，TypeScript 5.9.3 | [Vue 发布元数据](https://registry.npmjs.org/vue/3.5.46) · [TypeScript 发布元数据](https://registry.npmjs.org/typescript/5.9.3) | MVP 0.1 | 组件类型、契约类型和生产构建 | POC-04 运行类型检查，验证时间、数值和缺失状态的组件输入 | 类型检查和页面渲染通过，同一统计输出一致 | 待验证 |
| Vite 与 Vue 插件 | Vite 8.4.0，@vitejs/plugin-vue 6.0.11 | [Vite 发布元数据](https://registry.npmjs.org/vite/8.4.0) · [Vue 插件发布元数据](https://registry.npmjs.org/%40vitejs%2Fplugin-vue/6.0.11) | MVP 0.1 | 插件 peer 约束、开发代理与 Windows 路径 | POC-04 进行 Vue 构建、路由刷新、静态部署与同源 SSE 测试 | 可重复构建，静态路由正常，代理下首事件和恢复达标 | 待验证 |
| Vue Router、Pinia、Axios | Vue Router 4.6.5，Pinia 3.0.4，Axios 1.21.1 | [Router](https://registry.npmjs.org/vue-router/4.6.5) · [Pinia](https://registry.npmjs.org/pinia/3.0.4) · [Axios](https://registry.npmjs.org/axios/1.21.1) | MVP 0.1 | 登录切换、作用域状态和重试重复提交 | POC-04 验证导航、授权响应、退出清理和错误映射，SSE 与写操作分开 | 越权数据不能留在受影响视图，重复提交按原意图处理 | 待验证 |
| Tailwind CSS、shadcn-vue 和 Lucide | Tailwind CSS 与 Vite 插件 4.3.5，shadcn-vue CLI 2.9.0，lucide-vue-next 1.0.0 | [Tailwind](https://registry.npmjs.org/tailwindcss/4.3.5) · [Vite 插件](https://registry.npmjs.org/%40tailwindcss%2Fvite/4.3.5) · [shadcn-vue Vite 集成](https://www.shadcn-vue.com/docs/installation/vite) · [CLI](https://registry.npmjs.org/shadcn-vue/2.9.0) · [Lucide](https://registry.npmjs.org/lucide-vue-next/1.0.0) | MVP 0.1 | 生成的组件源、主题变量、样式扫描和键盘焦点 | POC-04 验证一个卡片和一个菜单组件的生成、样式与局部复用 | 生产构建样式齐备，视觉令牌、焦点和响应式结果符合设计规范 | 待验证 |
| ECharts | 6.1.0 | [ECharts 官方仓库](https://github.com/apache/echarts) · [发布元数据](https://registry.npmjs.org/echarts/6.1.0) | MVP 0.1，0.2 复用 | 图表尺寸、异常数值、动态数据和事件边界 | POC-04 用固定和动态数据渲染同一趋势组件 | 日期、单位、缺失值、缩放和图表数据均可核对，非法选项被拒 | 待验证 |
| Docker 与 Compose | Docker Desktop WSL 2 Linux 容器及 Compose 插件，版本和镜像 digest 待锁定 | [WSL 2](https://docs.docker.com/desktop/features/wsl/) · [Compose profiles](https://docs.docker.com/compose/how-tos/profiles/) | MVP 0.1 本地，P1 交付 | WSL 内存、容器架构、地址及存储权限 | 各 POC 记录 Engine、Compose、WSL 和镜像版本，按场景冷启动并停止 | 第 5 节可重放，镜像固定，不随场景启用未批准组件 | 待验证 |
| Nginx | 官方稳定版，镜像标识与 digest 待锁定 | [官方发布页](https://nginx.org/en/download.html) · [代理缓冲文档](https://nginx.org/en/docs/http/ngx_http_proxy_module.html#proxy_buffering) | POC-04 验证代理，P1 交付 | SSE 缓冲、空闲超时、Cookie 和路径 | 经代理测受理、断线、重连、撤权和期满终态 | 首事件时延及 A07/A09 通过，重连不触发新模型运行 | 待验证 |
| GitHub Actions | 受支持的运行器，JDK、Node 和 Action 提交引用待锁定 | [GitHub Actions 官方工作流文档](https://docs.github.com/en/actions/writing-workflows/workflow-syntax-for-github-actions) | P1 | CI 与本机环境、版本漂移和密钥暴露 | POC-07 验证等效依赖与模拟测试构建，并核对日志 | 运行器记录、版本及测试产物可复现，日志只含批准信息 | 待验证 |

## 3. AgentScope 2.0.5 源码核查

以下签名或配置来自 v2.0.5 标签。项目实现只采用经编译和实际运行证明的组合。应用侧接口仍按架构稿定义。

| 范围 | 已查证的公开接口或行为 | POC 检查 |
| --- | --- | --- |
| 生命周期 | io.agentscope.harness.agent.HarnessAgent 提供 builder()、prepareRun(List<Msg>, RuntimeContext)、streamEvents(Msg, RuntimeContext) 和 getToolkit()。AgentRun 提供 stream()、status()、cancel()。 | 一个持有者只订阅一次，记录终态。订阅关闭、中途取消、任务超时模拟与浏览器断开分别验证。框架流经应用转换再交付。 [HarnessAgent 源码](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.5/agentscope-harness/src/main/java/io/agentscope/harness/agent/HarnessAgent.java#L850) · [AgentRun 源码](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.5/agentscope-core/src/main/java/io/agentscope/core/agent/AgentRun.java#L103) |
| 工具注册 | Toolkit 提供 registerAgentTool(AgentTool)、registerTool(Object)、getToolNames() 和 getToolSchemas()。AgentTool 定义 callAsync(ToolCallParam)。 | 首选注册具体只读工具，观察实际随模型请求发送的 Schema 和调度结果。修改参数、未知工具、旧授权和并发请求应独立拒绝。 [Toolkit 源码](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.5/agentscope-core/src/main/java/io/agentscope/core/tool/Toolkit.java#L208) · [AgentTool 源码](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.5/agentscope-core/src/main/java/io/agentscope/core/tool/AgentTool.java#L40) |
| 限制默认工具 | Harness Builder 提供 toolsConfig(ToolsConfig)。ToolsConfig 的 defaultToolsEnabled 默认开启，公开 setDefaultToolsEnabled(boolean)、setStrictAllow(boolean)、setAllow(List<String>)、setDeny(List<String>)。源码说明空 allow 不产生该维度过滤，默认 allow 对部分平台工具留有例外。 | 候选为关闭默认工具、启用严格白名单、显式传入非空列表，配合关闭额外注册通道与应用级拒绝。零授权直接拒绝或澄清。确认实际 Schema 与可调度工具集都只包含授权只读工具，内置 Shell、Web、文件、记忆工具或未知 MCP 都不可达。 [ToolsConfig 源码](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.5/agentscope-harness/src/main/java/io/agentscope/harness/agent/tools/ToolsConfig.java#L29) · [Harness 注册路径](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.5/agentscope-harness/src/main/java/io/agentscope/harness/agent/HarnessAgent.java#L2560) |
| 上下文与状态 | RuntimeContext.builder() 支持 userId 和 sessionId。Harness Builder 有 stateStore(AgentStateStore)，所用版本提供 InMemoryAgentStateStore。标签文档列出 disableMemoryHooks() 和 disableMemoryTools()。 | 应用保存已授权任务及来源，候选使用短生命周期内存框架状态并关闭持久记忆功能。检查工作区、自动摘要、历史装配、重启和中途撤权，隔离以当下业务授权与实际数据流为准。 [RuntimeContext 源码](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.5/agentscope-core/src/main/java/io/agentscope/core/agent/RuntimeContext.java#L347) · [内存状态实现](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.5/agentscope-core/src/main/java/io/agentscope/core/state/InMemoryAgentStateStore.java) · [标签版本 Memory 文档](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.5/docs/v2/en/docs/harness/memory.md) |
| 结构化输出与审批 | 2.0.5 发布说明指出，框架生成的 Schema 默认不再强制 strict。工具许可行为与领域审批由各自的边界约束。 | 独立检查 Schema、参数、证据归属与动作。使用未经批准的写意图做无副作用反例，记录拒绝原因和零建单结果。 [官方发布说明](https://github.com/agentscope-ai/agentscope-java/releases/tag/v2.0.5) |

POC 优先核对运行时工具清单、Schema、拦截结果及隔离。应用用实际运行证据确认框架开关和状态范围，尤其关注允许列表、默认能力与 SDK 事件边界的组合。业务写权限仍在独立的人审入口和 Java 服务。

## 4. 第三阶段 POC 测试顺序

外部架构评审明确采用的方案后，使用隔离的最小环境、模拟数据和获准的模型试用额度。每项实验只验证明确问题，可单独重放。工程阶段再提交可审查的项目脚手架。先跑 P0 阻塞项，P1 组合在单独配置中记录，按影响范围裁定是否阻塞相应里程碑。

| 编号与阶段 | 验证步骤 | 通过证据与失败处理 |
| --- | --- | --- |
| POC-01 · Java 与业务底座 | 核对实际 JDK 和 Maven，读 effective POM、依赖树，检查 Boot BOM 和实际解析的 Jakarta、Jackson 与 Spring 版本。AgentScope BOM 及相关 Reactor/SDK 组合在 POC-02 验证。最小启动 MVC、Security、MyBatis-Plus。用临时 MySQL 测 Flyway 迁移、受控查询和授权 | 可重复启动和查询，跨租户、店铺及禁用状态正确，锁定记录可复核。解析或启动失败时给出最短复现、冲突来源和影响阶段 |
| POC-02 · Harness 最小链路 | 验证第 3 节的 API 和工具配置。先以可控返回检查生命周期和异常参数，再用 Qwen 完成一次实际受控工具调用、结构化输出和事件转换。模拟取消、两会话隔离、无工具角色及撤权 | 记录实际生效依赖、调用事件、Schema、实际工具集、超时终态和 A11 否定用例。存在额外通用工具、状态泄露或未验证写入时禁止启用 0.2 |
| POC-03 · 文档、对象存储与向量 | 锁定各自镜像和源码来源，验证 Milvus 版本、内嵌模式、资源。用两租户、有物理页号的模拟 PDF 走存储、解析、切片、嵌入、带 ACL 的召回和引用读取，模拟失败、停用、撤权与替换 | 页码与物理页一致，索引可重复，越权、失败及旧版本交付为零。记录模型维度、镜像来源、容量和启动版本。相应能力未通过则 0.2 的知识链路待评审 |
| POC-04 · Vue、GenUI 与 SSE | 固定 npm 锁定组合，验证一个固定报告视图和同数据的白名单组件。测真实浏览器含同源代理的 SSE 建立、断网、重连、撤权、服务重启、非法 JSON 和未注册动作 | 构建能复现，A06/A07/A09 适用路径通过，模型调用计数无重复，按 PRD 记录受理 P95 和超时终态。记录代理缓冲及 Cookie 行为 |
| POC-05 · 补货事务 | 用隔离临时用例验证同一预览多标识提交、同标识冲突、并发审批及同店 SKU 并发建单，模拟写前失败、事务回滚、提交后未响应、进程重启和权限政策并发变化 | 无第二份有效草案或待到货单，成功审计与建单同提交，未知结果锁定、结束后授权一次恢复。按 A04/A05/A08/A10 执行 |
| POC-06 · P1 消息与缓存 | 分开验证 RocketMQ 5.5.1 与候选 Starter 的解析、启动和收发，以及 Redis 8 和 Redisson 的缓存或限流。测试重复消费、重启、失败待办和权限撤回 | 相同文档版本只启用一次索引，故障可定位，缓存不复用旧授权。Starter 组装失败时记录原因，提交兼容适配或纯官方 Java 客户端备选 |
| POC-07 · P1 质量、模型与观测 | 冻结至少 20 条中文问法，测基础、混合、改写与重排。两供应方各一次调用，验证限流、回退。MCP 只读访问、Langfuse、OpenTelemetry 和监控分场景验证 | PRD 第 12.5 节九项分别出示证据，RAG Recall@5 暂定 ≥ 90%，错版本和越权交付均为零，运行链路可追踪且经过脱敏 |

POC 通过对真实依赖组合形成证据。完整 MVP 独立验收仍在对应实施里程碑执行。使用模拟回放的数据须注明来源，真实模型调用门槛单列记录。

## 5. 16 GB Windows 资源验证

| 场景 | 最小启动组合 | 按需启停及重点证据 |
| --- | --- | --- |
| MVP 0.1 / POC-01 | Windows 宿主 Java 和前端开发进程、MySQL 容器 | 只启所需依赖，记录冷启动及固定查询 P95。独立验证备份目录、时区和测试数据的可复现输入 |
| MVP 0.2 / POC-02 至 04 | 继承 0.1，完整知识链路加 Milvus Standalone 和应用 MinIO，连接获准的 Qwen 与 Embedding 服务 | Java/模型与摄取可先分段验证，最终同机组合测量一次。模型容器、RocketMQ、Redis 和监控不常驻。先验证 Milvus 嵌入 etcd 的实际 tag 与 digest，官方 8 GB VM 起点作为资源预算输入 |
| MVP 1.0 / POC-05 | 事务专项仅需 0.1 进程及 MySQL。完整演示继承 0.2 | 分别模拟停止模型、知识相关服务以及业务政策失效。验证已提交草案的审核、建单、查回执与恢复 |
| P1 / POC-06 与 07 | 以对应 MVP 核心组合为底，按任务加 RocketMQ、Redis 或观测出口 | MQ 启动按官方部署方式确认 Broker 所需的 NameServer、Proxy 或同进程选项，记录资源。观测、RAG 评测、模型路由和 MCP 分别运行，Langfuse 的具体验证形态须获批准 |

1. **记录环境**。Windows 版本、16 GB 可用物理内存、CPU/AVX2、WSL 2 版本、Docker Engine、Compose、JDK、Node、镜像 tag/digest、CPU 和内存配置。以宿主 IDE 和浏览器开启的实际环境采样。
2. **测量场景**。记录空闲基线、冷启动耗时、JVM RSS/堆、WSL VM、各容器 CPU 与内存、宿主可用内存、分页和磁盘 I/O。测固定数据、批量文档索引和至少一轮 PRD 的 5 并发会话、50 次固定输入。
3. **通过口径**。在记录的最小组合下完成对应场景，运行过程无 OOM、失控分页或服务重启。固定经营查询 P95 ≤ 1 秒，SSE 受理 P95 ≤ 2 秒，分析 45 秒内完成或有可解释终态，单轮工具调用 ≤ 8。使用 PRD 的样例规模，分别记录性能瓶颈和出站调用次数。
4. **超预算处理**。先停用非必要环境、减少摄取峰值并复测，保留 PRD 的验收基线。若依旧超出 16 GB，则报告组件占用、受影响的里程碑及经批准的分场景或远程验证选项。避免默认为结论所需引入额外中间件。

## 6. 验证记录与放行条件

POC 记录至少包含日期、测试编号、模块、实际版本与来源、环境、固定输入、依赖选择结果、观察值、通过或失败、日志位置和待决策项。建议分别记录状态为待验证、通过、失败或待补证，附测试范围。未实测的项目组合保持待验证。

- 对 P0 先确认 Java 主链路、授权及关键 SDK，再依据三段 MVP 顺序确认最低依赖集。缺少关键证据时记录是否影响当前里程碑。
- 对 P1 使用单独的真实运行证据。RocketMQ 自动装配、Langfuse 形态或依赖不通过时报告影响并提交备选，保持现有候选基线和待验证标记直至评审。
- 工程放行以对应阶段的成功用例、失败反例和可复现资源记录为依据。任何依赖坐标或架构调整通过 [决策记录](DECISIONS.md) 审核留痕。

### POC-01 实测记录

Temurin 21.0.12.1+1 与 Maven 3.9.12 在 Windows 11 上编译并启动 Boot 4.1.3。隔离的 MySQL 8.4.13 通过 Flyway 12.4.0、Connector/J 26.10.0 和 MyBatis-Plus Boot 4 Starter 3.5.18 的读写及回滚验证。8 个 JUnit 测试全部通过。MyBatis-Plus 路径的 Boot 4.1.0 和 Flyway 路径的 Jackson 3.1.1 由父 POM 管理为 4.1.3 和 3.1.8。Docker Engine 服务端为 BLOCKED，POC-01 采用便携 MySQL。POC-01 已通过外部评审。

[实测报告](poc/POC-01-REPORT.md) · [Effective POM](../poc/poc-01-java-baseline/evidence/effective-pom.xml) · [详细依赖树](../poc/poc-01-java-baseline/evidence/dependency-tree.txt) · [启动指标](../poc/poc-01-java-baseline/evidence/startup-metrics.json)

### POC-02 实测记录

Temurin 21.0.12.1+1、Maven 3.9.12 与 Spring Boot 4.1.3 在独立单模块中通过 39 个 JUnit 测试。AgentScope Harness、Core 和 DashScope 扩展均为 2.0.5。Maven 实际解析 SDK Jackson 2.21.8、Boot Jackson 3.1.8 与 Reactor 3.8.9。测试读取两代 Jackson 的运行时版本并验证工具参数、结构化结果、应用事件和 MVC JSON，保留 SDK 依赖。

可控模型路径的白名单、短生命周期状态、并发隔离、撤权、取消及超时为 **PASS**。预置 Skills 引入运行时工具的框架反例曾 **FAIL**，已用每轮新建空目录、拒绝预置内容和三层工具核验处理，并保存复验与原失败证据。真实 Qwen **BLOCKED**，需要本轮获准的 Key、模型标识、区域及调用额度。浏览器 SSE、代理、持久会话及与数据库底座的正式联合运行保持 **NOT_TESTED**。

[实测报告](poc/POC-02-REPORT.md) · [Effective POM](../poc/poc-02-agentscope-baseline/evidence/effective-pom.xml) · [详细依赖树](../poc/poc-02-agentscope-baseline/evidence/dependency-tree.txt) · [最终测试日志](../poc/poc-02-agentscope-baseline/evidence/maven-verify.log)
