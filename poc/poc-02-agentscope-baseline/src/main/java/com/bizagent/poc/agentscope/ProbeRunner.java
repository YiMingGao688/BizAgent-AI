package com.bizagent.poc.agentscope;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeoutException;

import io.agentscope.core.agent.AgentRun;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.UserMessage;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.state.InMemoryAgentStateStore;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.tools.ToolsConfig;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import com.bizagent.poc.agentscope.FixtureDirectory.Actor;
import com.bizagent.poc.agentscope.ProbeProtocol.Status;

/** 启动单次 Harness 任务，浏览器和其他观察者只订阅应用转换后的事件。 */
final class ProbeRunner {

    static final Duration DEFAULT_DEADLINE = Duration.ofSeconds(45);

    private static final String SYSTEM_PROMPT = """
            Answer a simulated e-commerce business question with the authorized read-only tools.
            Use SKU-01 and shop-01 for the fixture. Use 2026-11-20 for fixture sales.
            After using tools, return exactly one JSON object with one key "evidence".
            Its value must be a nonempty array of ref strings read from successful tool results.
            Do not put numbers, prose, actions or Markdown outside that JSON.
            """;

    private final FixtureDirectory directory;
    private final Path workspaces;
    private final Duration deadline;
    private final ResultDecoder decoder = new ResultDecoder();
    private final Map<String, ProbeRun> runs = new ConcurrentHashMap<>();

    ProbeRunner(FixtureDirectory directory, Path workspaces, Duration deadline) {
        if (deadline.isZero() || deadline.isNegative() || deadline.compareTo(DEFAULT_DEADLINE) > 0) {
            throw new IllegalArgumentException("The analysis deadline must be at most 45 seconds");
        }
        this.directory = directory;
        this.workspaces = workspaces;
        this.deadline = deadline;
    }

    /** 触发原运行一次，禁止把订阅动作当成新的模型调用。 */
    ProbeRun start(Actor actor, String sessionAlias, String prompt, Model provider) {
        ProbeRun run = new ProbeRun(directory, actor, sessionAlias);
        runs.put(run.id(), run);
        if (run.approved().isEmpty()) {
            run.finish(run.failure(Status.DENIED, "NO_AUTHORIZED_TOOLS"));
            return run;
        }

        var work = Mono.defer(() -> {
            HarnessAgent agent;
            try {
                Files.createDirectories(workspaces);
                Path workspace = Files.createTempDirectory(workspaces, "run-");
                agent = buildHarness(run, provider, workspace);
            } catch (Exception error) {
                return Mono.error(error);
            }

            AgentRun<AgentEvent> framework = agent.prepareRun(
                    List.of(new UserMessage(prompt)), run.context());
            if (!run.attach(framework)) {
                framework.cancel();
                return Mono.empty();
            }

            return framework.stream()
                    .doOnNext(run::capture)
                    .ofType(AgentResultEvent.class)
                    .map(AgentResultEvent::getResult)
                    .last()
                    .map(message -> {
                        run.requireActiveGrant();
                        return decoder.decode(run.id(), message.getTextContent(), run.facts());
                    });
        }).subscribeOn(Schedulers.boundedElastic())
                .timeout(deadline)
                .doFinally(signal -> run.releaseWorker())
                .subscribe(run::finish, error -> finishError(run, error));
        run.attachSubscription(work);
        return run;
    }

    ProbeRun get(String requestId) {
        return runs.get(requestId);
    }

    /**
     * 只允许应用新建的空目录。2.0.5 仍会组合已有工作区技能目录，
     * 并可在运行中增加技能加载工具，所以在框架接触目录前拒绝已有内容。
     */
    HarnessAgent buildHarness(ProbeRun run, Model provider, Path workspace) throws java.io.IOException {
        run.requireActiveGrant();
        if (run.approved().isEmpty()) {
            throw run.reject(Status.DENIED, "NO_AUTHORIZED_TOOLS");
        }
        if (Files.isSymbolicLink(workspace)) {
            throw run.reject(Status.DENIED, "UNAPPROVED_WORKSPACE");
        }
        try (var contents = Files.list(workspace)) {
            if (contents.findAny().isPresent()) {
                throw run.reject(Status.DENIED, "UNAPPROVED_WORKSPACE");
            }
        }

        Toolkit catalog = new Toolkit();
        List<String> allowed = run.approved().stream().sorted().toList();
        allowed.forEach(name -> catalog.registerAgentTool(new ReadOnlyProbeTool(name, run)));

        ToolsConfig tools = new ToolsConfig();
        tools.setDefaultToolsEnabled(false);
        tools.setStrictAllow(true);
        tools.setAllow(allowed);
        tools.setMcpServers(Map.of());

        var isolatedState = new InMemoryAgentStateStore();
        HarnessAgent agent = HarnessAgent.builder()
                .name("poc-02-readonly")
                .sysPrompt(SYSTEM_PROMPT)
                .model(new AuthorizedModel(provider, run))
                .workspace(workspace)
                .toolkit(catalog)
                .toolsConfig(tools)
                .stateStore(isolatedState)
                .disableSessionPersistence()
                .disableWorkspaceContext()
                .disableAtPathExpansion()
                .disableTranscript()
                .disableCompaction()
                .disableMemoryHooks()
                .disableMemoryTools()
                .disableFilesystemTools()
                .disableShellTool()
                .disableWebTools()
                .skillsEnabled(false)
                .disableDynamicSkills()
                .disableDefaultWorkspaceSkills()
                .disableSubagents()
                .disableDynamicSubagents()
                .enablePlanMode(false)
                .enableMetaTool(false)
                .enableTaskList(false)
                .enablePendingToolRecovery(false)
                .enableAgentTracingLog(false)
                .maxIters(12)
                .build();
        run.inspectToolkit(agent.getToolkit().getToolNames(), agent.getStateStore());
        return agent;
    }

    /** 失败交付只使用应用错误码，防止外部错误体或原始模型输入进入结果。 */
    private void finishError(ProbeRun run, Throwable error) {
        if (error instanceof TimeoutException) {
            run.finish(run.failure(Status.TIMED_OUT, "DEADLINE"));
        } else if (run.rejection() != null) {
            var rejection = run.rejection();
            run.finish(run.failure(rejection.status, rejection.code));
        } else if (error instanceof ResultDecoder.InvalidSelection) {
            run.finish(run.failure(Status.INVALID_RESULT, "INVALID_EVIDENCE"));
        } else {
            run.finish(run.failure(Status.FAILED, "FRAMEWORK_FAILURE"));
        }
    }

    /** 验证模型真正拿到的 Schema 仍与该运行许可一致。 */
    private record AuthorizedModel(Model delegate, ProbeRun run) implements Model {
        @Override
        public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools, GenerateOptions options) {
            return Flux.defer(() -> {
                run.requireActiveGrant();
                var names = new HashSet<String>();
                if (tools != null) {
                    for (ToolSchema schema : tools) {
                        if (!names.add(schema.getName()) || !Boolean.TRUE.equals(schema.getStrict())
                                || schema.getParameters() == null
                                || !Boolean.FALSE.equals(schema.getParameters().get("additionalProperties"))) {
                            return Flux.error(run.reject(Status.DENIED, "MODEL_SCHEMA_MISMATCH"));
                        }
                    }
                }
                if (!names.equals(run.approved())) {
                    return Flux.error(run.reject(Status.DENIED, "MODEL_SCHEMA_MISMATCH"));
                }
                return delegate.stream(messages, tools, options);
            });
        }

        @Override
        public String getModelName() {
            return delegate.getModelName();
        }
    }
}
