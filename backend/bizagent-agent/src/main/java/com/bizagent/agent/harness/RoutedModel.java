package com.bizagent.agent.harness;

import com.bizagent.agent.config.AssistantModels.Entry;
import com.bizagent.agent.dto.AgentAnswer.ModelState;
import com.bizagent.agent.governance.ModelJournal;
import com.bizagent.agent.governance.ModelRouter;
import com.bizagent.common.telemetry.AiTelemetry.BudgetExceeded;
import com.bizagent.common.telemetry.AiTelemetry.Kind;
import com.bizagent.common.telemetry.AiTelemetry.Tokens;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.model.transport.HttpTransportException;
import io.agentscope.core.util.JsonUtils;
import reactor.core.Exceptions;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** 只在首请求、无模型响应和无工具执行时切换一次，复用同一个已授权 Harness 运行。 */
final class RoutedModel implements Model {
    private final ModelRouter router;
    private final ModelJournal journal;
    private final BusinessTurn turn;
    private final Entry fallback;
    private final AtomicReference<Entry> selected;
    private final AtomicBoolean switched = new AtomicBoolean();

    RoutedModel(ModelRouter router, ModelJournal journal, BusinessTurn turn, ModelRouter.Plan plan) {
        this(router, journal, turn, plan.primary(), plan.fallback());
    }

    RoutedModel(ModelRouter router, ModelJournal journal, BusinessTurn turn, Entry primary, Entry fallback) {
        this.router = router;
        this.journal = journal;
        this.turn = turn;
        this.fallback = fallback;
        selected = new AtomicReference<>(primary);
    }

    @Override
    public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> schemas, GenerateOptions options) {
        return Flux.defer(() -> {
            var first = selected.get();
            // 估算 SDK 消息、工具 Schema 和协议包络。用量落库时以供应商的实际 Token 为准。
            int input = inputBound(messages, schemas);
            var emitted = new AtomicBoolean();
            return send(first, messages, schemas, options, input).doOnNext(reply -> emitted.set(true))
                    .onErrorResume(failure -> {
                        var problem = classify(failure);
                        if (canSwitch(messages, emitted.get(), problem, input)) {
                            selected.set(fallback);
                            journal.stage(turn.trace(), "FALLBACK", fallback.spec().key(), Instant.now(), "OK", problem.code());
                            return send(fallback, messages, schemas, options, input)
                                    .onErrorMap(other -> terminal(other, classify(other)));
                        }
                        return Flux.error(terminal(failure, problem));
                    });
        });
    }

    /** 复用已选模型、用量计量和供应商上限。纯布局修复禁止传工具或通过模型切换重新发送。 */
    Flux<ChatResponse> streamLayoutRepair(List<Msg> messages, GenerateOptions options) {
        List<ToolSchema> none = List.of();
        return send(selected.get(), messages, none, options, inputBound(messages, none));
    }

    /** 保守预留消息、工具参数及协议包络。 */
    private int inputBound(List<Msg> messages, List<ToolSchema> schemas) {
        return JsonUtils.getJsonCodec().toJson(messages).getBytes(StandardCharsets.UTF_8).length
                + JsonUtils.getJsonCodec().toJson(schemas).getBytes(StandardCharsets.UTF_8).length + 2048;
    }

    /** 每次真实出站同时满足预算、部署授权请求数和当前认证。失败不由 SDK 再次发送。 */
    private Flux<ChatResponse> send(Entry slot, List<Msg> messages, List<ToolSchema> schemas, GenerateOptions options, int input) {
        return Flux.defer(() -> {
            var current = turn.requireCurrent();
            if (turn.trace().manualModel() != null) current.requirePermission(ModelRouter.SELECT);
            if (input + ModelRouter.MAX_OUTPUT > slot.spec().contextTokens()) {
                return Flux.error(new ProviderProblem("CONTEXT_LIMIT", false));
            }
            var ticket = journal.reserve(turn.trace(), Kind.CHAT, slot.spec().key(), input, ModelRouter.MAX_OUTPUT);
            if (!slot.reserve()) {
                ticket.finish(null, "NOT_SENT", "REQUEST_LIMIT");
                return Flux.error(new ProviderProblem("REQUEST_LIMIT", true));
            }
            var usage = new AtomicReference<ChatUsage>();
            return Flux.defer(() -> slot.model().stream(messages, schemas, options))
                    .timeout(Duration.ofSeconds(slot.spec().timeoutSeconds()))
                    .switchIfEmpty(Flux.error(new ProviderProblem("EMPTY_PROVIDER_RESPONSE", false)))
                    .doOnNext(reply -> {
                        if (reply.getUsage() != null) usage.set(reply.getUsage());
                    }).doOnComplete(() -> ticket.finish(tokens(usage.get(), slot.spec().simulated()), "OK", null))
                    .doOnError(error -> {
                        var problem = classify(error);
                        ticket.finish(tokens(usage.get(), slot.spec().simulated()), "FAILED", problem.code());
                        if (problem.cooldown()) router.cool(slot.spec().key(), "HTTP_429".equals(problem.code()));
                    }).doOnCancel(() -> ticket.finish(tokens(usage.get(), slot.spec().simulated()), "CANCELLED", "CANCELLED"));
        });
    }

    private boolean canSwitch(List<Msg> messages, boolean emitted, Failure failure, int input) {
        return fallback != null && failure.switchable() && !emitted && turn.modelCalls() == 1
                && messages.stream().noneMatch(msg -> msg.hasContentBlocks(ToolResultBlock.class))
                && fallback.ready() && input + ModelRouter.MAX_OUTPUT <= fallback.spec().contextTokens()
                && journal.affordable(turn.trace(), fallback.spec(), input) && switched.compareAndSet(false, true);
    }

    private Throwable terminal(Throwable err, Failure failure) {
        if (err instanceof AssistantFailure) return err;
        var reason = "MODEL_BUDGET_EXCEEDED".equals(failure.code()) ? AssistantFailure.Reason.MODEL_BUDGET_EXCEEDED
                : "TIMEOUT".equals(failure.code()) ? AssistantFailure.Reason.TIMED_OUT : AssistantFailure.Reason.MODEL_UNAVAILABLE;
        return turn.reject(reason);
    }

    /** 只保留状态码和有限错误种类。异常正文可能携带地址、令牌或输入内容。 */
    static Failure classify(Throwable failure) {
        for (Throwable cause = Exceptions.unwrap(failure); cause != null; cause = cause.getCause()) {
            if (cause instanceof AssistantFailure) return new Failure("AGENT_GUARD", false, false);
            if (cause instanceof BudgetExceeded) return new Failure("MODEL_BUDGET_EXCEEDED", true, false);
            if (cause instanceof ProviderProblem problem) return new Failure(problem.getMessage(), problem.retry, false);
            if (cause instanceof TimeoutException || cause instanceof java.net.http.HttpTimeoutException) return new Failure("TIMEOUT", true, true);
            if (cause instanceof HttpTransportException transport && transport.getStatusCode() != null) {
                int code = transport.getStatusCode();
                boolean temporary = code == 429 || code >= 500 && code < 600;
                return new Failure("HTTP_" + code, temporary, temporary);
            }
            if (cause instanceof IOException) return new Failure("CONNECTION", true, true);
        }
        return new Failure("PROVIDER_PROTOCOL", false, false);
    }

    /** SDK 报告正缓存量才视为已知。未区分缺字段与零的真实响应保持为空。 */
    static Tokens tokens(ChatUsage usage, boolean simulated) {
        return usage == null ? null : new Tokens(usage.getInputTokens(), usage.getOutputTokens(),
                simulated || usage.getCachedTokens() > 0 ? usage.getCachedTokens() : null);
    }

    ModelState state() {
        var spec = selected.get().spec();
        return new ModelState(spec.provider(), spec.modelId());
    }

    @Override public String getModelName() { return selected.get().spec().modelId(); }

    record Failure(String code, boolean switchable, boolean cooldown) {}

    private static final class ProviderProblem extends RuntimeException {
        final boolean retry;
        ProviderProblem(String issue, boolean retry) { super(issue); this.retry = retry; }
    }
}
