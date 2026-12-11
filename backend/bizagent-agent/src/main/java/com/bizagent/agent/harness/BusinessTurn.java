package com.bizagent.agent.harness;

import com.bizagent.agent.dto.AgentAnswer.Data;
import com.bizagent.agent.dto.AgentAnswer.Evidence;
import com.bizagent.agent.dto.AgentAnswer.Execution;
import com.bizagent.agent.dto.AgentAnswer.Scope;
import com.bizagent.agent.dto.ConversationViews.ToolStep;
import com.bizagent.agent.dto.ConversationViews.TurnContext;
import com.bizagent.agent.mcp.SupplierMcpClient;
import com.bizagent.common.telemetry.AiTelemetry;
import com.bizagent.common.telemetry.AiTraceScope;
import com.bizagent.iam.api.IamRequestAccess;
import com.bizagent.iam.api.IamSession;
import com.bizagent.knowledge.api.KnowledgeQueries;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.tool.ToolCallParam;
import org.springframework.security.access.AccessDeniedException;

import java.util.Arrays;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.bizagent.agent.harness.AssistantFailure.Reason;

/** 单轮可信会话、三层白名单与实际查询事实的持有者。 */
final class BusinessTurn {
    static final int TOOL_LIMIT = 8;
    private final String requestId;
    private final String subject;
    private final long userId;
    private final Scope scope;
    private final IamRequestAccess recheck;
    private final TurnContext memory;
    private final Consumer<ToolStep> progress;
    private final KnowledgeQueries knowledge;
    private final SupplierMcpClient suppliers;
    private final AiTelemetry telemetry;
    private final AiTelemetry.Context trace;
    private final ToolProtocolTrace protocol;
    private final Map<String, BusinessTool.Kind> approved;
    private final Map<String, Evidence> facts = new LinkedHashMap<>();
    private final AtomicReference<AssistantFailure> failure = new AtomicReference<>();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicInteger toolAttempts = new AtomicInteger();
    private final AtomicInteger admitted = new AtomicInteger();
    private final AtomicInteger modelCalls = new AtomicInteger();
    private final AtomicBoolean layoutRepair = new AtomicBoolean();
    private final AtomicBoolean rewriteAvailable = new AtomicBoolean(true);
    private final Map<String, Integer> toolInvocations = new HashMap<>();

    BusinessTurn(IamSession initial, IamRequestAccess recheck) {
        this(initial, recheck, UUID.randomUUID().toString(), TurnContext.EMPTY, step -> {}, null);
    }

    BusinessTurn(IamSession initial, IamRequestAccess recheck, String requestId, TurnContext memory,
                 Consumer<ToolStep> progress, KnowledgeQueries knowledge) {
        this(initial, recheck, requestId, memory, progress, knowledge, null);
    }

    BusinessTurn(IamSession initial, IamRequestAccess recheck, String requestId, TurnContext memory,
                 Consumer<ToolStep> progress, KnowledgeQueries knowledge, AiTelemetry telemetry) {
        this(initial, recheck, requestId, memory, progress, knowledge, telemetry, null);
    }

    BusinessTurn(IamSession initial, IamRequestAccess recheck, String requestId, TurnContext memory,
                 Consumer<ToolStep> progress, KnowledgeQueries knowledge, AiTelemetry telemetry, SupplierMcpClient suppliers) {
        this.recheck = recheck;
        this.requestId = requestId;
        this.memory = memory;
        this.progress = progress;
        this.knowledge = knowledge;
        this.suppliers = suppliers;
        this.telemetry = telemetry;
        this.trace = AiTraceScope.current();
        this.protocol = ToolProtocolTrace.forTask(requestId);
        var shop = initial.requireShop(IamSession.DASHBOARD_READ, null, null);
        this.userId = initial.userId();
        this.scope = new Scope(shop.tenantId(), initial.tenant().name(), shop.id(), shop.name());
        this.subject = shop.tenantId() + "/" + shop.id() + "/" + userId;
        this.approved = Arrays.stream(BusinessTool.Kind.values()).filter(kind -> initial.permissions().contains(kind.permission))
                .filter(kind -> kind != BusinessTool.Kind.KNOWLEDGE || knowledge != null)
                .filter(kind -> kind != BusinessTool.Kind.SUPPLIER || suppliers != null && suppliers.enabled())
                .collect(Collectors.toUnmodifiableMap(kind -> kind.name, kind -> kind));
        if (approved.isEmpty()) {
            throw reject(Reason.DENIED);
        }
    }

    String requestId() { return requestId; }
    AiTelemetry.Context trace() { return trace; }
    ToolProtocolTrace protocol() { return protocol; }
    void stage(String stage, String label, Instant started, String state, String reason) {
        if (telemetry != null) telemetry.stage(trace, stage, label, started, state, reason);
    }
    Scope scope() { return scope; }
    TurnContext memory() { return memory; }
    IamRequestAccess recheck() { return recheck; }
    KnowledgeQueries knowledge() { return knowledge; }
    SupplierMcpClient suppliers() { return suppliers; }
    /** 同一任务即使请求多次知识工具，也只为首次检索开放一次补充查询。 */
    KnowledgeQueries.RewriteContext knowledgeContext() {
        return new KnowledgeQueries.RewriteContext(memory.sku(), memory.days(), memory.knowledgeQuery(), rewriteAvailable.getAndSet(false));
    }
    Map<String, BusinessTool.Kind> approved() { return approved; }
    int modelCalls() { return modelCalls.get(); }

    /** 工具轮次结束后的可选纯布局请求，延续本轮模型次数上限并重新读取授权。 */
    boolean admitLayoutRepair() {
        requireCurrent();
        if (modelCalls.get() >= TOOL_LIMIT + 1 || !layoutRepair.compareAndSet(false, true)) return false;
        modelCalls.incrementAndGet();
        return true;
    }

    RuntimeContext context() {
        return RuntimeContext.builder().userId(subject).sessionId(requestId).put(BusinessTurn.class, this).build();
    }

    /** 核验原 Session、店铺、工具权限和历史及本轮的来源，授权变化时停止后续交付。 */
    IamSession requireCurrent() {
        checkOpen();
        try {
            var current = recheck.current();
            if (current.userId() != userId) {
                throw reject(Reason.DENIED);
            }
            current.requireShop(IamSession.DASHBOARD_READ, scope.tenantId(), scope.shopId());
            for (var kind : approved.values()) {
                current.requirePermission(kind.permission);
            }
            memory.history().permissions().forEach(current::requirePermission);
            var historyCitations = memory.history().citations();
            if (knowledge == null && !historyCitations.isEmpty()) throw reject(Reason.DENIED);
            if (knowledge != null) {
                var currentCitations = evidence().values().stream()
                        .map(Evidence::data).filter(com.bizagent.agent.dto.AgentAnswer.Knowledge.class::isInstance)
                        .map(com.bizagent.agent.dto.AgentAnswer.Knowledge.class::cast)
                        .flatMap(found -> found.knowledge().references().stream())
                        .map(KnowledgeQueries.Reference::chunkId);
                var citations = Stream.concat(historyCitations.stream(), currentCitations).distinct().toList();
                knowledge.requireReferences(current, citations);
            }
            checkOpen();
            return current;
        } catch (AccessDeniedException denied) {
            throw reject(Reason.DENIED);
        }
    }

    /** 复核真正进入模型的完整工具 Schema。 */
    void verifySchemas(List<ToolSchema> schemas) {
        requireCurrent();
        if (schemas == null || schemas.size() != approved.size()) {
            throw rejectTool("SCHEMA_COUNT");
        }
        var seen = new java.util.HashSet<String>();
        for (var schema : schemas) {
            var kind = approved.get(schema.getName());
            if (kind == null || !seen.add(schema.getName()) || !Boolean.TRUE.equals(schema.getStrict())
                    || !kind.parameters().equals(schema.getParameters())) {
                throw rejectTool("SCHEMA_MEMBER_OR_STRICTNESS");
            }
        }
        if (modelCalls.incrementAndGet() > TOOL_LIMIT + 1) {
            throw reject(Reason.TOOL_LIMIT);
        }
    }

    /** SDK 开始事件和真正函数入口分别计数，异常路径也不能放开调用额度。 */
    void observe(AgentEvent event) {
        if (event instanceof ToolCallStartEvent start) {
            protocol.start(start.getToolCallName(), start.getToolCallId());
            checkTool(start.getToolCallName());
            if (toolAttempts.incrementAndGet() > TOOL_LIMIT) {
                throw reject(Reason.TOOL_LIMIT);
            }
            requireCurrent();
            int invocation = toolAttempts.get();
            toolInvocations.put(start.getToolCallId(), invocation);
            progress.accept(new ToolStep(invocation, start.getToolCallName(), false));
        } else if (event instanceof ToolResultEndEvent result) {
            protocol.sdkResult(result.getToolCallName(), result.getToolCallId(), result.getState());
            // SDK 可在应用调度前拒绝参数，失败终态无需公开报文。
            if (result.getState() != ToolResultState.SUCCESS) {
                throw rejectTool("SDK_RESULT_NON_SUCCESS");
            }
            checkTool(result.getToolCallName());
            Integer invocation = toolInvocations.remove(result.getToolCallId());
            if (invocation != null) {
                requireCurrent();
                progress.accept(new ToolStep(invocation, result.getToolCallName(), true));
            }
        }
    }

    void checkTool(String name) {
        checkOpen();
        if (name == null || !approved.containsKey(name)) {
            throw rejectTool("TOOL_NOT_APPROVED");
        }
    }

    IamSession admit(BusinessTool.Kind kind, ToolCallParam param) {
        RuntimeContext context = param.getRuntimeContext();
        if (context == null || context.get(BusinessTurn.class) != this || !subject.equals(context.getUserId())
                || !requestId.equals(context.getSessionId()) || param.getToolUseBlock() == null
                || !kind.name.equals(param.getToolUseBlock().getName())) {
            throw rejectTool("INVOCATION_CONTEXT_OR_NAME");
        }
        checkTool(kind.name);
        if (admitted.incrementAndGet() > TOOL_LIMIT) {
            throw reject(Reason.TOOL_LIMIT);
        }
        return requireCurrent();
    }

    /** 查询返回后再次复核，确保并发撤权时事实不会被加入模型上下文。 */
    Evidence record(BusinessTool.Kind kind, Map<String, Object> args, Data data) {
        requireCurrent();
        synchronized (facts) {
            checkOpen();
            String ref = requestId + "-" + (facts.size() + 1);
            var result = new Evidence(ref, kind.name, args, data);
            facts.put(ref, result);
            return result;
        }
    }

    Map<String, Evidence> evidence() {
        synchronized (facts) {
            return Map.copyOf(facts);
        }
    }

    List<Execution> executions() {
        synchronized (facts) {
            return facts.values().stream()
                    .map(fact -> new Execution(fact.tool(), fact.arguments(), fact.ref())).toList();
        }
    }

    void verifyCatalog(Set<String> names) {
        if (!approved.keySet().equals(names)) {
            throw rejectTool("TOOLKIT_CATALOG");
        }
    }

    /** 站点只用于旁路取证，终态仍保留先发生的同一原因。 */
    AssistantFailure rejectTool(String site) {
        protocol.branch(site);
        return reject(Reason.REJECTED_TOOL);
    }

    AssistantFailure reject(Reason reason) {
        return failure.updateAndGet(current -> current == null ? new AssistantFailure(reason) : current);
    }

    void close() { closed.set(true); }

    private void checkOpen() {
        AssistantFailure rejected = failure.get();
        if (rejected != null) {
            throw rejected;
        }
        if (closed.get()) {
            throw reject(Reason.DENIED);
        }
    }
}
