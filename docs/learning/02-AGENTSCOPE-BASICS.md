# AgentScope 2.0.5 入门 · BizAgent AI POC-02

本实验在 Java 21 和 Spring Boot 4.1.3 中运行真正的 HarnessAgent。`ControlledModel` 在进程内按测试条件生成模型响应，框架仍负责传递消息、生成工具 Schema、调用工具和发出事件。真实 Qwen 的前置条件和验证状态见 [POC-02 报告](../poc/POC-02-REPORT.md)。

## HarnessAgent 与 Model

`io.agentscope.harness.agent.HarnessAgent` 是 Agent 运行入口。它把系统提示、`Model`、工具集合、状态存储和中间件装配在一起。应用在 `ProbeRunner.buildHarness(...)` 为每轮分析创建一个实例，使用 `prepareRun(List<Msg>, RuntimeContext)` 得到一次运行句柄。 [ProbeRunner.java](../../poc/poc-02-agentscope-baseline/src/main/java/com/bizagent/poc/agentscope/ProbeRunner.java) · [HarnessAgent v2.0.5 源码](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.5/agentscope-harness/src/main/java/io/agentscope/harness/agent/HarnessAgent.java)

`io.agentscope.core.model.Model` 是模型适配契约。`stream(List<Msg>, List<ToolSchema>, GenerateOptions)` 返回 `Flux<ChatResponse>`。本次的 `ProbeRunner.AuthorizedModel.stream(...)` 先比对实际 Schema 与本轮白名单，再委托给 `ControlledModel.stream(...)`。`QwenCandidate.build(...)` 用真实的 `DashScopeChatModel.builder()` 构造候选适配器，离线测试仅验证构造与模型名。 [ControlledModel.java](../../poc/poc-02-agentscope-baseline/src/test/java/com/bizagent/poc/agentscope/ControlledModel.java) · [QwenCandidate.java](../../poc/poc-02-agentscope-baseline/src/main/java/com/bizagent/poc/agentscope/QwenCandidate.java) · [Model v2.0.5 源码](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.5/agentscope-core/src/main/java/io/agentscope/core/model/Model.java)

## Toolkit、AgentTool 与参数

`Toolkit` 管理可用工具。`registerAgentTool(...)` 注册具体实现，`getToolNames()` 可以核对构建后的目录。`AgentTool` 是单个工具的元数据和执行契约。`ReadOnlyProbeTool` 通过 `getParameters()` 提供 Schema，通过 `getStrict()` 标明严格模式，并在 `callAsync(ToolCallParam)` 复核上下文、店铺、字段及类型。下面是 `ProbeRunner.buildHarness(...)` 中的代码节选。 [ReadOnlyProbeTool.java](../../poc/poc-02-agentscope-baseline/src/main/java/com/bizagent/poc/agentscope/ReadOnlyProbeTool.java) · [Toolkit v2.0.5 源码](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.5/agentscope-core/src/main/java/io/agentscope/core/tool/Toolkit.java) · [AgentTool v2.0.5 源码](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.5/agentscope-core/src/main/java/io/agentscope/core/tool/AgentTool.java)

```java
Toolkit catalog = new Toolkit();
List<String> allowed = run.approved().stream().sorted().toList();
allowed.forEach(name -> catalog.registerAgentTool(new ReadOnlyProbeTool(name, run)));

ToolsConfig tools = new ToolsConfig();
tools.setDefaultToolsEnabled(false);
tools.setStrictAllow(true);
tools.setAllow(allowed);
tools.setMcpServers(Map.of());
```

只读工具返回固定模拟事实。`queryInventory` 返回库存，`querySalesStatistics` 返回指定日期和支付口径的销售金额。`ProbeRun.record(...)` 给执行成功的事实分配本轮证据 ID。工具结果以 JSON 作为 `ToolResultBlock` 内容进入下一次模型请求。应用最后只采纳模型选中的有效证据 ID，并从本轮事实生成数字及摘要。 [ProbeRun.java](../../poc/poc-02-agentscope-baseline/src/main/java/com/bizagent/poc/agentscope/ProbeRun.java) · [ResultDecoder.java](../../poc/poc-02-agentscope-baseline/src/main/java/com/bizagent/poc/agentscope/ResultDecoder.java)

## Msg 与 RuntimeContext

`Msg` 是框架消息类型。`new UserMessage(prompt)` 把本轮用户请求交给框架，工具请求和工具结果也作为消息内容流转。`AgentResultEvent.getResult()` 返回最终 `Msg`，应用用 `getTextContent()` 提取待校验内容。

`RuntimeContext` 为单次运行携带服务端身份、会话范围和按类型绑定的对象。下面是 `ProbeRun.context()` 的实际代码。调用工具时，`ToolCallParam.getRuntimeContext()` 将该上下文交给应用，`verifyToolContext(...)` 复核运行对象、主体、会话和当前权限。会话别名相同的不同租户仍使用不同的作用域和 `InMemoryAgentStateStore`。 [ProbeRun.java](../../poc/poc-02-agentscope-baseline/src/main/java/com/bizagent/poc/agentscope/ProbeRun.java) · [Msg v2.0.5 源码](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.5/agentscope-core/src/main/java/io/agentscope/core/message/Msg.java) · [RuntimeContext v2.0.5 源码](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.5/agentscope-core/src/main/java/io/agentscope/core/agent/RuntimeContext.java)

```java
return RuntimeContext.builder()
        .userId(actor.scopedUserId())
        .sessionId(frameworkSession)
        .put(ProbeRun.class, this)
        .build();
```

## 一次工具调用的完整路径

```mermaid
sequenceDiagram
    participant App as ProbeRunner / ProbeRun
    participant H as HarnessAgent / AgentRun
    participant M as AuthorizedModel / ControlledModel
    participant T as Toolkit / ReadOnlyProbeTool
    participant D as ResultDecoder
    participant View as 授权应用订阅者

    App->>H: prepareRun(UserMessage, RuntimeContext)
    App->>H: 唯一订阅 AgentRun.stream()
    H->>M: stream(Msg, ToolSchema, GenerateOptions)
    M-->>H: ChatResponse 携带 ToolUseBlock
    H-->>App: ToolCallStartEvent
    H->>T: 调度 AgentTool.callAsync(ToolCallParam)
    T->>App: 校验当前授权和范围并登记事实
    T-->>H: ToolResultBlock JSON
    H-->>App: ToolResultEndEvent
    H->>M: 工具结果随消息进入下一次 stream()
    M-->>H: 最终 JSON 中的证据 ID
    H-->>App: AgentResultEvent
    App->>D: decode(requestId, text, 本轮事实)
    D-->>App: Result 含可信证据与数据
    App-->>View: 已映射事件与唯一终态
```

## AgentRun 生命周期与流式事件

`prepareRun(...)` 返回尚未启动的 `AgentRun<AgentEvent>`。`AgentRun.stream()` 首次订阅驱动任务，`status()` 可观察 `CREATED`、`QUEUED`、`RUNNING` 及终态。`termination()` 可观察已完成、失败或已取消。应用在 `ProbeRun.cancel()` 调用 `AgentRun.cancel()`，并用 Reactor `timeout(...)` 限制整轮耗时。正常预算是 45 秒和最多 8 次工具调用。超时用例用 2 秒加速，并断言待响应的模型流被取消。运行结束后应用释放该轮框架句柄和内存状态引用。 [HarnessLifecycleTest.java](../../poc/poc-02-agentscope-baseline/src/test/java/com/bizagent/poc/agentscope/HarnessLifecycleTest.java) · [AgentRun v2.0.5 源码](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.5/agentscope-core/src/main/java/io/agentscope/core/agent/AgentRun.java)

框架流实际产生了 `MODEL_CALL_START`、`TOOL_CALL_START`、`TOOL_RESULT_END`、`TEXT_BLOCK_DELTA`、`AGENT_RESULT` 等事件。`ProbeRun.capture(...)` 提取必要的开始与完成信号，`finish(...)` 发布结果可用事件及唯一终态。`observe(...)` 从独立应用流读取已映射事件，订阅和交付时复核授权。追加应用订阅不会再启动原 `AgentRun`。 [模拟运行事件记录](../../poc/poc-02-agentscope-baseline/evidence/tool-and-event-observation.json)

## Jackson 2 与 3 的边界

类路径实测同时存在 `com.fasterxml.jackson.databind` 2.21.8 和 `tools.jackson.databind` 3.1.8，两代映射器使用不同包名。Boot MVC 用 Jackson 3 写出 `ProbeProtocol.Result`，真实回环 HTTP 客户端将结果反序列化为同一应用类型。`ResultDecoder` 用独立配置的 Jackson 3 检查模型证据 JSON。`ReadOnlyProbeTool.readArguments(...)` 用 Jackson 2 对 SDK 原始工具参数做严格解析，通过 `JsonUtils.getJsonCodec().toJson(...)` 生成框架工具消息。边界传递明确字段或 JSON，应用 DTO 中不存放 SDK 的 Jackson 类型。已实测 `LocalDate`、`BigDecimal`、`SaleState`、额外字段及重复键。 [ProbeMvcTest.java](../../poc/poc-02-agentscope-baseline/src/test/java/com/bizagent/poc/agentscope/ProbeMvcTest.java) · [依赖树](../../poc/poc-02-agentscope-baseline/evidence/dependency-tree.txt)

## 默认工具的风险与三层检查

通用执行、文件读取及网络工具会扩大模型可触及的资源。`ToolsConfig.setAllow(...)` 在列表为空时不会提供所需过滤，零授权角色在创建 Agent 以前就被拒绝。版本 2.0.5 会组合已有工作区的 `skills` 目录，相关中间件可在运行中引入 `load_skill_through_path`。实验使用应用新建的空目录，并在构建前拒绝已有内容。运行时仍核对三层证据。 [ToolsConfig v2.0.5 源码](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.5/agentscope-harness/src/main/java/io/agentscope/harness/agent/tools/ToolsConfig.java) · [HarnessSkillMiddleware v2.0.5 源码](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.5/agentscope-harness/src/main/java/io/agentscope/harness/agent/middleware/HarnessSkillMiddleware.java)

1. 构建后用 `getToolkit().getToolNames()` 核对静态目录。
2. 每次调用模型前核对 `Model.stream(...)` 收到的实际工具集合、重复名称、`strict` 和 `additionalProperties`。
3. 在 `AgentTool.callAsync(...)` 复核本轮身份、权限、店铺、参数及工具预算，并记录实际成功执行的工具。 [HarnessPermissionsTest.java](../../poc/poc-02-agentscope-baseline/src/test/java/com/bizagent/poc/agentscope/HarnessPermissionsTest.java)

## 理解题与答案

1. **`prepareRun(...)` 调用后，模型何时执行？**  
   答。首次订阅 `AgentRun.stream()` 时启动。页面的应用事件订阅走 `ProbeRun.observe(...)`。
2. **怎样知道实际给模型的工具只有已授权工具？**  
   答。在 `AuthorizedModel.stream(...)` 核对实际传入的 `ToolSchema`，并和构建后 `Toolkit` 目录及真实工具调度记录比对。
3. **两个租户都使用 `same-alias` 会串用状态吗？**  
   答。并发用例验证了不同的服务端主体、会话标识和独占内存状态。相同 SKU 在两个固定租户中分别返回 17 和 61。
4. **模型返回的 JSON 中为什么只接受证据 ID？**  
   答。`ResultDecoder` 只接受本轮已记录的唯一引用。应用从工具事实填充数字、日期和摘要，旧请求引用、未知字段和动作都被拒绝。
5. **已经设置 `strict`，为什么还要再做一次权限和参数验证？**  
   答。`strict` 是 Schema 属性，模型响应仍可能带额外字段和未知名称，授权也可能在模型响应前被撤销。调度及交付必须按当前范围校验。

