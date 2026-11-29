# POC-02 · AgentScope Java 2.0.5 最小链路验证报告

**记录日期** 2026-11-27（UTC+08:00）  
**结论** 可控模型验证 **PASS**，真实 Qwen 联调 **BLOCKED**，等待外部 POC 评审。

## 1. 验证目标和实际环境

复用 POC-01 已获评审认可的 Java、Maven、Spring Boot 基线，在新单模块中运行真实 HarnessAgent。验证两个只读工具、权限、短生命周期内存、结构化结果以及应用订阅。数据是固定模拟记录。独立复核 POC-01 的 25 个工程文件及持久证据，SHA-256 与本轮开始时相同。 [POC-01 报告](POC-01-REPORT.md)

| 项目 | 实测环境 |
| --- | --- |
| 操作系统 | Windows 11 家庭版 10.0.26200，amd64，系统默认编码 UTF-8 |
| Shell 和内存 | PowerShell 7.6.9，开始时可用物理内存 3.87 GiB（瞬时读数） |
| JDK 与 Maven | Eclipse Temurin 21.0.12.1+1 LTS，Maven 3.9.12 |
| Web 运行 | Spring Boot 4.1.3，Tomcat 11.0.27，随机回环端口，Spring MVC 和服务端 Session |
| 运行资源 | JVM 及本进程内临时目录与固定数据。Docker Engine 沿用已知环境阻塞，本次不作为前置条件 |
| 真实模型 | 无本轮已确认的模型与区域组合或调用额度授权，模型服务请求 0 次 |

## 2. 依赖坐标和 Jackson 共存

| 范围 | 实际 Maven 坐标或版本 |
| --- | --- |
| 父 POM | `org.springframework.boot:spring-boot-starter-parent:4.1.3` |
| Web、认证 | `org.springframework.boot:spring-boot-starter-webmvc:4.1.3`、`org.springframework.boot:spring-boot-starter-security:4.1.3`。`org.springframework:spring-webmvc:7.0.11`、`org.springframework.security:spring-security-core:7.1.3`、`jakarta.annotation:jakarta.annotation-api:3.0.0` |
| AgentScope | 直接声明 `io.agentscope:agentscope-harness:2.0.5`、`io.agentscope:agentscope-extensions-model-dashscope:2.0.5`，实际引入 `io.agentscope:agentscope-core:2.0.5` |
| 模型 SDK 与流 | `com.alibaba:dashscope-sdk-java:2.22.9`、`io.projectreactor:reactor-core:3.8.9`（AgentScope 声明 3.8.2，由 Boot 管理） |
| Jackson 2 | `com.fasterxml.jackson.core:jackson-databind:2.21.8`、`jackson-core:2.21.8`、共享 `jackson-annotations:2.21`。AgentScope 发布依赖的 databind 2.21.1 由 Boot 管理成 2.21.8 |
| Jackson 3 | `tools.jackson.core:jackson-databind:3.1.8`、`jackson-core:3.1.8`。由 Boot MVC 引入并实测作为 HTTP JSON 映射器 |
| 自动化测试 | `org.springframework.boot:spring-boot-starter-test:4.1.3`、`org.junit.jupiter:junit-jupiter:6.0.3`、`org.apache.maven.plugins:maven-surefire-plugin:3.5.6` |

POC 使用精确 AgentScope 模块坐标，由 Boot 管理共享依赖。两代 Jackson 均保留。工具入参用 Jackson 2 按原始 JSON 严格解析，工具结果以 SDK `JsonUtils` 编码。Java 应用用 Jackson 3 验证证据选择、转换应用事件记录及输出 MVC 结果。测试读取了两代运行时版本，使用真实 HTTP 验证 `LocalDate`、`BigDecimal`（金额 `1288.30`）、`PAID` 枚举及 DTO 往返。受测链路无 Jackson 链接或类型转换错误。 [Effective POM](../../poc/poc-02-agentscope-baseline/evidence/effective-pom.xml) · [详细依赖树](../../poc/poc-02-agentscope-baseline/evidence/dependency-tree.txt) · [AgentScope Core 发布 POM](https://repo.maven.apache.org/maven2/io/agentscope/agentscope-core/2.0.5/agentscope-core-2.0.5.pom) · [Boot BOM](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-dependencies/4.1.3/spring-boot-dependencies-4.1.3.pom)

## 3. 固定标签 API 和实际使用位置

源码依据官方 `v2.0.5` tag，随后由 Maven 编译和运行测试核对。获取的标签源码 ZIP SHA-256 为 `15CBC15A39580367769ACB733C1D6E9CC1D712BD1ED7EC4FDF511A1FC9F2FDB4`。 [AgentScope v2.0.5 发布](https://github.com/agentscope-ai/agentscope-java/releases/tag/v2.0.5)

| API | 已运行的用途 |
| --- | --- |
| `HarnessAgent.builder()`、`toolkit(...)`、`toolsConfig(...)`、`stateStore(...)`、`getToolkit()`、`getStateStore()` | 本轮独立实例、工作区和状态。显式关停默认工具、文件、Shell、Web、持久会话、记忆、Skills 与子智能体的相应功能。 [ProbeRunner.java](../../poc/poc-02-agentscope-baseline/src/main/java/com/bizagent/poc/agentscope/ProbeRunner.java) |
| `ToolsConfig.setDefaultToolsEnabled(false)`、`setStrictAllow(true)`、`setAllow(...)`、`setMcpServers(Map.of())` | 非空工具名单、无 MCP 配置。零授权角色在构造前直接拒绝。 [ToolsConfig 源码](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.5/agentscope-harness/src/main/java/io/agentscope/harness/agent/tools/ToolsConfig.java) |
| `Toolkit.registerAgentTool(...)`、`getToolNames()`、`AgentTool.callAsync(ToolCallParam)`、`ToolCallParam.getRuntimeContext()`、`getToolUseBlock()` | 显式注册只读工具，核验 SDK 实际目录，调度时复核可信上下文、参数、店铺与预算。 [ReadOnlyProbeTool.java](../../poc/poc-02-agentscope-baseline/src/main/java/com/bizagent/poc/agentscope/ReadOnlyProbeTool.java) |
| `Model.stream(List<Msg>, List<ToolSchema>, GenerateOptions)`、`ToolSchema.getName()`、`getParameters()`、`getStrict()` | 在实际模型边界核验运行时 Schema，再交给可控模型。本轮同一 Schema 随两次模型调用进入测试适配器。 [ControlledModel.java](../../poc/poc-02-agentscope-baseline/src/test/java/com/bizagent/poc/agentscope/ControlledModel.java) |
| `new UserMessage(...)`、`RuntimeContext.builder()`、`put(...)`、`HarnessAgent.prepareRun(...)`、`AgentRun.stream()`、`status()`、`termination()`、`cancel()`、`AgentResultEvent.getResult()`、`Msg.getTextContent()` | 上下文绑定、单次任务、终态、取消及最终消息提取。 [ProbeRun.java](../../poc/poc-02-agentscope-baseline/src/main/java/com/bizagent/poc/agentscope/ProbeRun.java) · [AgentRun 源码](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.5/agentscope-core/src/main/java/io/agentscope/core/agent/AgentRun.java) |
| `DashScopeChatModel.builder().apiKey(...).modelName(...).enableSearch(false).enableEncrypt(false).stream(true).build()` | 使用合成凭据离线构造并读取模型名。 [QwenCandidate.java](../../poc/poc-02-agentscope-baseline/src/main/java/com/bizagent/poc/agentscope/QwenCandidate.java) |

## 4. 模型 Schema、实际工具和结果

正例输入为「请核对库存和销售」。可控模型依据中文关键词返回预编排的工具响应，并从工具结果取证据 ID。框架的实际工具循环、运行时 Schema、事件及事实严格校验完整执行。实际捕获点为 `Model.stream(...)`，真实供应商 HTTP 请求待验证。 [完整模型输入 Schema、工具 JSON 和结果](../../poc/poc-02-agentscope-baseline/evidence/tool-and-event-observation.json)

| 工具 | 实际 Schema 参数 | 测试事实 |
| --- | --- | --- |
| `queryInventory` | 对象。必填 `shopId`、`sku`，均为 string。`strict=true`、`additionalProperties=false` | 服务端限定 `shop-01`，SKU `SKU-01`，可售 17 件 |
| `querySalesStatistics` | 对象。必填 `date`（string/date）、`minimumGross`（number，最小 0）、`shopId`（string）、`status`（string，枚举 `PAID`）。`strict=true`、`additionalProperties=false` | 服务端限定 `shop-01`，2026-11-20 支付金额 `1288.30` |

两工具角色的构建后 Toolkit、实际模型 Schema 和正常调度均为这两项。仅库存角色的三层均只有 `queryInventory`；强制返回销售工具的反例被拒绝。零授权角色没有框架句柄、模型请求或调度。两个租户使用相同店铺编号、SKU 与并发会话别名时分别看到库存 17 和 61。 [授权与隔离用例](../../poc/poc-02-agentscope-baseline/src/test/java/com/bizagent/poc/agentscope/HarnessPermissionsTest.java) · [运行生命周期用例](../../poc/poc-02-agentscope-baseline/src/test/java/com/bizagent/poc/agentscope/HarnessLifecycleTest.java)

模型最后只能提交形如 `{"evidence":["本轮事实引用"]}` 的选择。`ResultDecoder` 使用本轮工具记录逐项解析，生成 `requestId`、`status`、`summary`、`evidence`、`data`。非法 JSON、未知字段、重复键、尾随 JSON、伪造或上一轮证据 ID、伪造业务数字、审批动作均失败关闭。 `SUCCESS` 案例的服务端摘要为「已核验 2 项工具事实」。 [ResultDecoder.java](../../poc/poc-02-agentscope-baseline/src/main/java/com/bizagent/poc/agentscope/ResultDecoder.java)

## 5. 事件记录和安全反例

一次成功运行捕获到 `AGENT_START`、`MODEL_CALL_START`、`TOOL_CALL_START`、`TOOL_CALL_DELTA`、`TOOL_RESULT_END`、`TEXT_BLOCK_DELTA`、`AGENT_RESULT`、`AGENT_END` 等 SDK 事件。应用层观测序号如下，业务数据经核验后以受保护 MVC 结果交付。 [完整事件记录](../../poc/poc-02-agentscope-baseline/evidence/tool-and-event-observation.json)

```text
1 ACCEPTED
2 TOOL_STARTED      queryInventory
3 TOOL_STARTED      querySalesStatistics
4 TOOL_FINISHED     queryInventory
5 TOOL_FINISHED     querySalesStatistics
6 RESULT_AVAILABLE  SUCCESS
7 TERMINAL          SUCCESS
```

- 单个工作者订阅框架运行。新应用订阅重放本次已映射事件，实际模型请求数保持 2。每次交付复核当前用户、租户和工具授权。
- 撤权测试让模型在返回工具请求前等待。撤权后释放响应，调度和后续订阅交付被拒，原订阅不再收到事件，HTTP 历史结果读取得到 403。已交付的数据无法撤回。
- 模拟模型注入 Shell、文件、任意 HTTP、任意 SQL、未知 MCP、技能和异步等待工具名称。拒绝结果未执行任何已登记业务工具，也未交付工具事实。额外字段、非法日期、枚举、金额、重复原始键及篡改店铺参数在应用边界被拒绝。没有给这些名称注册处理器。
- 默认限制为 8 次工具调用和总计 45 秒。第 9 次不进入业务查询；2 秒加速超时用例验证模型流被取消。真实 `AgentRun.cancel()` 返回框架取消终态。框架异常只以应用错误码产生唯一终态。终态包括 `SUCCESS`、`DENIED`、`INVALID_RESULT`、`FAILED`、`TIMED_OUT`、`CANCELLED`。

### 验证中发现的失败与处理

**工作区预置 Skills**。修复前，向 Harness 直接传入包含模拟 `skills/ignored/SKILL.md` 等文件的预置目录，构建后的 Toolkit 仍为两项授权业务工具。同一运行的模型调用边界出现 `load_skill_through_path`，其 Schema 未声明 `additionalProperties=false`。首轮反例为 **FAIL**，实际应用守卫在委托给可控模型前报出 `MODEL_SCHEMA_MISMATCH`。诊断日志保留了实际工具列表和堆栈。固定标签的 `composeSkillRepositories(...)` 会独立组合已有工作区的技能目录，`HarnessSkillMiddleware` 可在运行期注册路径加载工具。最终实现为每轮创建空工作区，并在构造前拒绝有内容或为符号链接的目录。保留工具目录、实际模型 Schema、实际调度三处复核。最终回归验证已预置目录被拒，且父目录中的模拟提示、技能、子智能体和工具配置不会进入运行。使用预置工作区不属于可放行条件。 [原始异常及诊断](../../poc/poc-02-agentscope-baseline/evidence/workspace-negative-before-fix.log) · [HarnessAgentBuilderSupport v2.0.5](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.5/agentscope-harness/src/main/java/io/agentscope/harness/agent/HarnessAgentBuilderSupport.java#L877) · [HarnessSkillMiddleware v2.0.5](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.5/agentscope-harness/src/main/java/io/agentscope/harness/agent/middleware/HarnessSkillMiddleware.java)

**Maven 插件下载**。第一次测试因 Maven Central 连接超时而无法下载 Surefire 3.5.6 POM。当次测试为 **BLOCKED**，未运行 JUnit。将 POC-01 缓存中相同版本的缺失制品及来源元数据读取到 POC-02 独立缓存，POM SHA-256 为 `A9FE60995E2BF4146E3BDD4E4A12737BDAFD23CFFA52626AF57E2162CB077EE1`。本轮离线恢复后完成解析、编译、测试及打包。复现脚本同时向 Maven 传入项目专用的用户和全局设置文件，确保离线缓存的 Central 来源 ID 与解析配置一致。 [初次解析错误](../../poc/poc-02-agentscope-baseline/evidence/initial-resolution-failure.log)

## 6. 复现命令与测试结论

在项目根目录运行 PowerShell。使用 Maven Central 解析的环境可直接运行命令。当前机器已具备 POC-02 独立缓存，可对同一命令加 `-Offline`。脚本用本实验的 `target` 保存 Maven 设置、缓存、测试的中间产物，用 `evidence` 保存成功日志、依赖解析和模拟数据观测。测试使用本地回环端口及一次性模拟登录凭据。 [invoke-poc02.ps1](../../poc/poc-02-agentscope-baseline/scripts/invoke-poc02.ps1)

```powershell
java -version
mvn -version
.\poc\poc-02-agentscope-baseline\scripts\invoke-poc02.ps1 -Offline
```

实际最终验证调用 `mvn verify`、`help:effective-pom` 和 `dependency:tree -Dverbose`。39 个 JUnit 测试全部通过，0 失败、0 错误、0 跳过，并生成 Spring Boot JAR。本次构建用时 13.605 秒，测试上下文记录启动 1.994 秒。数字为本次单次记录。 [最终 Maven 日志](../../poc/poc-02-agentscope-baseline/evidence/maven-verify.log)

| 验证内容 | 最终状态 | 实际证据 |
| --- | --- | --- |
| Java 21、Maven、Spring Boot 4.1.3 | **PASS** | 依赖解析、真实回环服务与可执行 JAR 打包 |
| Harness 与只读事实 | **PASS（可控模型）** | `HarnessPositiveTest` 1 项，实际调用两项工具、证据、Schema、事件 |
| 权限与输入反例 | **PASS（可控模型）** | `HarnessPermissionsTest` 30 项，三层工具权限、空授权、工作区隔离、非法参数、未知动作及总预算 |
| 生命周期、状态与撤权 | **PASS（可控模型）** | `HarnessLifecycleTest` 6 项，并发隔离、旧引用拒绝、撤权、取消、超时和异常 |
| MVC JSON 和 Jackson 2/3 | **PASS** | `ProbeMvcTest` 中实际 HTTP 往返、会话及撤权，运行时读出 2.21.8 与 3.1.8；输入反例覆盖严格解析 |
| DashScope 适配器构造 | **PASS（离线）** | `ProbeMvcTest` 中调用候选 `qwen-plus` 构造器，检查名称和缺少合成配置时的拒绝 |
| 真实 Qwen 工具调用 | **BLOCKED** | 等待本轮获准的模型 ID、区域、凭据和额度。没有发送任何模型请求 |
| 浏览器 SSE、断线恢复、代理缓冲 | **NOT_TESTED** | 本轮只验证框架事件到应用事件及订阅授权，实际网络链路留给 POC-04 |
| 持久化会话、RAG、MCP 与完整 GenUI | **NOT_TESTED** | 本次使用应用内存和结构化协议，无这些业务链路的运行记录 |

## 7. 剩余风险和下一阶段建议

1. 真实 Qwen 受账户区域、模型版本、工具 Schema 支持、流式返回和计费差异影响。本轮只有通用凭据存在性信号，未读取其值。获准后通过环境变量或安全注入提供可用 API Key，确认实际模型 ID、服务区域、获准额度以及一次联调上限。仍用同一白名单和结果验证，单列实际模型日志，保存脱敏的 Schema、工具响应、结构化结果及事件。可控模型的关键词选路不能衡量真实中文意图识别质量。
2. 保留每轮独占空工作区和三层运行时检查。升级 Harness 或扩展技能、MCP 和历史读取前重跑反例，重新核对运行时工具来源。
3. POC 的授权来自内存模拟目录，实际项目需以可信 RBAC、存储和业务查询贯通。已传输的数据无法撤回。POC-04 复核代理、重连、积压队列和撤权后的实际交付；原生或系统层沙箱未做验证。
4. 等待外部 POC-02 评审。按既定验证计划和单独授权进入后续 POC。 [技术验证计划](../03-TECH-STACK.md)

