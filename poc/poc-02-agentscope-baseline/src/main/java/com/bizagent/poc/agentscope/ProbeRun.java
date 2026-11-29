package com.bizagent.poc.agentscope;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import io.agentscope.core.agent.AgentRun;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.state.AgentStateStore;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import com.bizagent.poc.agentscope.FixtureDirectory.Actor;
import com.bizagent.poc.agentscope.ProbeProtocol.Event;
import com.bizagent.poc.agentscope.ProbeProtocol.EventType;
import com.bizagent.poc.agentscope.ProbeProtocol.Fact;
import com.bizagent.poc.agentscope.ProbeProtocol.Result;
import com.bizagent.poc.agentscope.ProbeProtocol.Status;

/** 单次应用任务，拥有框架运行及经过权限控制的订阅。 */
final class ProbeRun {

    static final int TOOL_LIMIT = 8;

    private final String requestId = UUID.randomUUID().toString();
    private final FixtureDirectory directory;
    private final Actor actor;
    private final String frameworkSession;
    private final Set<String> approved;
    private final Map<String, Fact> facts = new LinkedHashMap<>();
    private final List<String> dispatches = new ArrayList<>();
    private final List<String> frameworkEvents = new ArrayList<>();
    private final Sinks.Many<Event> events = Sinks.many().replay().limit(32);
    private final Sinks.One<Result> settlement = Sinks.one();

    private volatile Result result;
    private volatile Rejected rejection;
    private volatile AgentRun<AgentEvent> framework;
    private volatile Set<String> toolkitNames = Set.of();
    private volatile AgentRun.Status lastFrameworkStatus;
    private AgentStateStore stateStore;
    private Disposable subscription;
    private int sequence;
    private int attempts;
    private int admitted;

    ProbeRun(FixtureDirectory directory, Actor actor, String sessionAlias) {
        this.directory = directory;
        this.actor = actor;
        this.frameworkSession = actor.scopedUserId() + "/" + sessionAlias;
        this.approved = Set.copyOf(directory.tools(actor));
        fire(EventType.ACCEPTED, null, null);
    }

    String id() { return requestId; }

    Actor actor() { return actor; }

    Set<String> approved() { return approved; }

    Set<String> toolkitNames() { return toolkitNames; }

    synchronized List<String> dispatches() { return List.copyOf(dispatches); }

    synchronized List<String> frameworkEvents() { return List.copyOf(frameworkEvents); }

    synchronized Map<String, Fact> facts() { return Map.copyOf(facts); }

    Result result() { return result; }

    AgentRun<AgentEvent> framework() { return framework; }

    synchronized AgentStateStore stateStore() { return stateStore; }

    synchronized AgentRun.Status frameworkStatus() {
        return framework == null ? lastFrameworkStatus : framework.status();
    }

    Rejected rejection() { return rejection; }

    RuntimeContext context() {
        return RuntimeContext.builder()
                .userId(actor.scopedUserId())
                .sessionId(frameworkSession)
                .put(ProbeRun.class, this)
                .build();
    }

    synchronized void inspectToolkit(Set<String> actual, AgentStateStore isolatedStore) {
        if (!approved.equals(actual)) {
            throw reject(Status.DENIED, "TOOLKIT_MISMATCH");
        }
        toolkitNames = Set.copyOf(actual);
        if (result == null) {
            stateStore = isolatedStore;
        }
    }

    synchronized boolean attach(AgentRun<AgentEvent> run) {
        if (result != null) {
            return false;
        }
        framework = run;
        return true;
    }

    synchronized void attachSubscription(Disposable subscriber) {
        if (result == null) {
            subscription = subscriber;
        } else if (result.status() == Status.CANCELLED) {
            subscriber.dispose();
        }
    }

    /** 终止后保留观测状态，释放运行句柄和该轮独占的框架内存。 */
    synchronized void releaseWorker() {
        if (framework != null) {
            lastFrameworkStatus = framework.status();
        }
        framework = null;
        stateStore = null;
        subscription = null;
    }

    /** 在每次模型调用及实际只读执行前复查当前授权，并拒绝已关闭的任务。 */
    void requireActiveGrant() {
        if (result != null) {
            throw reject(Status.DENIED, "RUN_CLOSED");
        }
        if (!approved.equals(directory.tools(actor))) {
            throw reject(Status.DENIED, "GRANT_CHANGED");
        }
        if (rejection != null) {
            throw rejection;
        }
    }

    synchronized void verifyToolContext(String name, RuntimeContext context) {
        if (context == null || context.get(ProbeRun.class) != this
                || !actor.scopedUserId().equals(context.getUserId())
                || !frameworkSession.equals(context.getSessionId())
                || !approved.contains(name)) {
            throw reject(Status.DENIED, "TOOL_CONTEXT");
        }
        requireActiveGrant();
        if (admitted >= TOOL_LIMIT) {
            throw reject(Status.FAILED, "TOOL_BUDGET");
        }
        admitted++;
    }

    /** 以 SDK 工具开始事件计数，超限时在实际工具入口失败关闭。 */
    synchronized void capture(AgentEvent event) {
        if (result != null) {
            return;
        }
        frameworkEvents.add(event.getType().name());
        if (event instanceof ToolCallStartEvent start) {
            attempts++;
            String name = start.getToolCallName();
            if (!approved.contains(name) || !approved.equals(directory.tools(actor))) {
                reject(Status.DENIED, "TOOL_NOT_AUTHORIZED");
            } else if (attempts > TOOL_LIMIT) {
                reject(Status.FAILED, "TOOL_BUDGET");
            }
            fire(EventType.TOOL_STARTED, approved.contains(name) ? name : null, null);
        } else if (event instanceof ToolResultEndEvent end) {
            fire(EventType.TOOL_FINISHED,
                    approved.contains(end.getToolCallName()) ? end.getToolCallName() : null, null);
        }
    }

    /** 记录本次请求内真正成功的只读查询及其可信事实。 */
    synchronized Fact record(Fact data) {
        requireActiveGrant();
        if (dispatches.size() >= TOOL_LIMIT) {
            throw reject(Status.FAILED, "TOOL_BUDGET");
        }
        String ref = requestId + "-" + (dispatches.size() + 1);
        Fact fact = new Fact(ref, data.tool(), data.shopId(), data.sku(), data.date(),
                data.availableStock(), data.grossPaid(), data.saleState());
        dispatches.add(fact.tool());
        facts.put(ref, fact);
        return fact;
    }

    synchronized Rejected reject(Status status, String code) {
        if (rejection == null) {
            rejection = new Rejected(status, code);
        }
        return rejection;
    }

    synchronized void finish(Result candidate) {
        if (result != null) {
            return;
        }
        if (candidate.status() == Status.SUCCESS && !approved.equals(directory.tools(actor))) {
            candidate = failure(Status.DENIED, "GRANT_CHANGED");
        }
        result = candidate;
        if (result.status() == Status.SUCCESS) {
            fire(EventType.RESULT_AVAILABLE, null, result.status());
        }
        fire(EventType.TERMINAL, null, result.status());
        events.tryEmitComplete();
        settlement.tryEmitValue(result);
    }

    Result failure(Status status, String code) {
        return new Result(requestId, status, code, List.of(), List.of());
    }

    void cancel() {
        AgentRun<AgentEvent> owned;
        Disposable active;
        synchronized (this) {
            finish(failure(Status.CANCELLED, "CANCELLED"));
            owned = framework;
            active = subscription;
        }
        if (owned != null) {
            owned.cancel();
        }
        if (active != null) {
            active.dispose();
        }
    }

    Result await(Duration timeout) {
        return settlement.asMono().block(timeout);
    }

    boolean canObserve(Actor viewer) {
        return actor.equals(viewer) && approved.equals(directory.tools(viewer));
    }

    Flux<Event> observe(Actor viewer) {
        return Flux.defer(() -> {
            if (!canObserve(viewer)) {
                return Flux.error(new Rejected(Status.DENIED, "SUBSCRIPTION_SCOPE"));
            }
            return events.asFlux().handle((event, output) -> {
                if (canObserve(viewer)) {
                    output.next(event);
                } else {
                    output.error(new Rejected(Status.DENIED, "SUBSCRIPTION_SCOPE"));
                }
            });
        });
    }

    private void fire(EventType type, String tool, Status status) {
        events.tryEmitNext(new Event(requestId, ++sequence, type, tool, status));
    }

    static final class Rejected extends RuntimeException {
        final Status status;
        final String code;

        Rejected(Status status, String code) {
            super(code);
            this.status = status;
            this.code = code;
        }
    }
}
