package com.bizagent.agent.harness;

import com.bizagent.agent.mcp.SupplierContract;
import io.agentscope.core.hook.Hook;
import io.agentscope.core.hook.HookEvent;
import io.agentscope.core.hook.PostActingEvent;
import io.agentscope.core.hook.PostReasoningEvent;
import io.agentscope.core.hook.PreActingEvent;
import io.agentscope.core.hook.ReasoningChunkEvent;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.transport.HttpRequest;
import io.agentscope.core.model.transport.HttpResponse;
import io.agentscope.core.model.transport.HttpTransport;
import io.agentscope.core.tool.ToolValidator;
import io.agentscope.core.util.JsonUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** 隔离验收用的只读协议观测。只输出固定标签、字段类型、计数和本轮别名。 */
public final class ToolProtocolTrace implements Hook {
    private static final String FLAG = "bizagent.ai.tool-diagnostics";
    private static final Logger LOG = LoggerFactory.getLogger(ToolProtocolTrace.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern TASK = Pattern.compile("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}");
    private static final Map<String, BusinessTool.Kind> TOOLS = Arrays.stream(BusinessTool.Kind.values())
            .collect(Collectors.toUnmodifiableMap(kind -> kind.name, kind -> kind));
    private static final Set<String> FIELDS = Set.of("days", "sku", "query", "topK", "tenantId", "shopId");
    private static final Set<String> FINISH = Set.of("tool_calls", "stop", "length", "content_filter");
    private static final ToolProtocolTrace OFF = new ToolProtocolTrace(null);
    private static final int MAX_EVENTS = 256;
    private static final int MAX_WIRE_CHARS = 32_768;
    private static final int MAX_ARGS_CHARS = 3_000;
    private final String task;
    private final Map<String, String> aliases = new HashMap<>();
    private final Map<String, Integer> declarationRounds = new HashMap<>();
    private final Set<String> adapterCalls = new HashSet<>();
    private final Set<String> businessCalls = new HashSet<>();
    private final Map<String, String> sdkInputChecks = new HashMap<>();
    private int modelRound;
    private int events;

    private ToolProtocolTrace(String task) { this.task = task; }

    /** 为实际业务任务建立独立观测，非 UUID 诊断主体使用随机别名。 */
    static ToolProtocolTrace forTask(String task) {
        if (!Boolean.getBoolean(FLAG)) return OFF;
        return new ToolProtocolTrace(task != null && TASK.matcher(task).matches() ? task : UUID.randomUUID().toString());
    }

    boolean enabled() { return task != null; }

    /** 包装供应商传输的响应旁路。请求、原响应帧及订阅次数照常传给 SDK。 */
    public static HttpTransport observeDashScope(HttpTransport delegate) {
        if (!Boolean.getBoolean(FLAG)) return delegate;
        return new HttpTransport() {
            @Override public Flux<String> stream(HttpRequest request) {
                return Flux.deferContextual(context -> {
                    Wire wire = context.getOrDefault(Wire.class, null);
                    if (wire == null) wire = forTask(null).new Wire(0);
                    Wire observed = wire;
                    return delegate.stream(request).doOnNext(observed::frame)
                            .doFinally(signal -> observed.end(signal.name()));
                });
            }

            @Override public HttpResponse execute(HttpRequest request) {
                var response = delegate.execute(request);
                // 同步 execute 无 Reactor Context。使用独立探针号，仅记录返回帧的形状。
                var wire = forTask(null).new Wire(0);
                wire.frame(response.getBody());
                wire.end("SYNC_HTTP_" + response.getStatusCode());
                return response;
            }

            @Override public void close() { delegate.close(); }
        };
    }

    /** 用 Reactor Context 在网络线程与本轮 Harness 之间携带同一个安全关联号。 */
    <T> Flux<T> onModelRound(Flux<T> flux, int round) {
        if (!enabled()) return flux;
        synchronized (this) {
            modelRound = round;
            // 保留同一 ID 的脱敏别名，入口状态只属于当前模型请求。
            adapterCalls.clear();
            businessCalls.clear();
            sdkInputChecks.clear();
        }
        return flux.contextWrite(context -> context.put(Wire.class, new Wire(round)));
    }

    /** 记录实际 SDK 累积块和调度前后状态。既不改写事件，也不参与许可判定。 */
    @Override public <T extends HookEvent> Mono<T> onEvent(T event) {
        if (event instanceof ReasoningChunkEvent chunk) {
            var accumulated = chunk.getAccumulated();
            if (accumulated != null) accumulated.getContentBlocks(ToolUseBlock.class)
                    .forEach(tool -> block("SDK_ACCUMULATING", tool));
        } else if (event instanceof PostReasoningEvent done) {
            done.getReasoningMessage().getContentBlocks(ToolUseBlock.class)
                    .forEach(tool -> {
                        block("SDK_AGGREGATED", tool);
                        rememberSdkInputCheck(tool);
                    });
        } else if (event instanceof PreActingEvent acting) {
            block("SDK_PRE_ACTING", acting.getToolUse());
        } else if (event instanceof PostActingEvent acting) {
            var call = acting.getToolUse();
            resultState("SDK_POST_ACTING", call.getName(), call.getId(), acting.getToolResult().getState());
        }
        return Mono.just(event);
    }

    void block(String phase, ToolUseBlock call) {
        if (!enabled() || call == null) return;
        var content = call.getContent();
        emit(phase, Map.of("tool", name(call.getName()), "call", alias(call.getId()),
                "callState", call.getState() == null ? "ABSENT" : call.getState().name(),
                "malformed", call.hasMalformedArguments(), "argChars", content == null ? 0 : content.length(),
                "rawShape", shape(readArguments(content)), "parsedShape", javaShape(call.getInput())));
    }

    void start(String tool, String id) {
        if (enabled()) emit("SDK_TOOL_START", Map.of("tool", name(tool), "call", alias(id)));
    }

    void adapterEntry(BusinessTool.Kind kind, ToolUseBlock call) {
        if (!enabled()) return;
        String id = alias(call == null ? null : call.getId());
        synchronized (this) {
            remember(adapterCalls, id);
            emit("ADAPTER_ENTER", Map.of("tool", kind.name, "call", id));
        }
        block("APP_TOOL_USE", call);
    }

    void businessEntry(BusinessTool.Kind kind, String id) {
        if (!enabled()) return;
        String key = alias(id);
        synchronized (this) {
            remember(businessCalls, key);
            emit("BUSINESS_ENTER", Map.of("tool", kind.name, "call", key));
        }
    }

    private synchronized void resultState(String phase, String tool, String id, ToolResultState state) {
        String key = alias(id);
        boolean adapterEntered = adapterCalls.contains(key);
        String origin = state == ToolResultState.SUCCESS ? "COMPLETED"
                : adapterEntered ? "AFTER_ADAPTER_ENTRY" : "BEFORE_ADAPTER_ENTRY";
        emit(phase, Map.of("tool", name(tool), "call", key, "state", state == null ? "ABSENT" : state.name(),
                "adapterEntered", adapterEntered, "businessEntered", businessCalls.contains(key), "origin", origin,
                "sdkInputCheck", sdkInputChecks.getOrDefault(key, "NOT_OBSERVED")));
    }

    /**
     * SDK 结束事件只公开状态。观测器对已累积的参数使用相同的 SDK Schema 校验器复核，
     * 单独标记旁路结果，不记录 SDK 可能包含模型字段和值的原始报错。
     */
    private synchronized void rememberSdkInputCheck(ToolUseBlock call) {
        if (!enabled() || call == null || call.getName() == null) return;
        String key = alias(call.getId());
        var kind = TOOLS.get(call.getName());
        if (kind == null || !key.startsWith("c")) return;
        if (call.hasMalformedArguments()) {
            sdkInputChecks.put(key, "SDK_MARKED_MALFORMED");
            return;
        }
        String raw = call.getContent();
        if (raw == null || raw.length() > MAX_ARGS_CHARS) return;
        String check;
        try {
            String input = JsonUtils.getJsonCodec().toJson(call.getInput());
            if (input.length() > MAX_ARGS_CHARS) return;
            check = ToolValidator.validateInput(input, kind.parameters()) == null ? "SCHEMA_OK" : "SCHEMA_REJECTED";
        } catch (RuntimeException diagnosticFailure) {
            check = "RECHECK_UNAVAILABLE";
        }
        sdkInputChecks.put(key, check);
    }

    void sdkResult(String tool, String id, ToolResultState state) {
        if (enabled()) resultState("SDK_RESULT_END", tool, id, state);
    }

    void branch(String site) {
        if (enabled()) emit("REJECT_BRANCH", Map.of("site", site));
    }

    void fragment(ToolUseBlock tool, String decision) {
        if (enabled()) emit("APP_FRAGMENT_CHECK", Map.of("call", alias(tool.getId()), "decision", decision));
    }

    void args(BusinessTool.Kind kind, String id, String field, String reason) {
        if (enabled()) emit("APP_ARGUMENT_REJECT", Map.of("tool", kind.name, "call", alias(id),
                "field", field, "reason", reason));
    }

    /** Jackson 错误可能包含未经信任的字段和值，只匹配固定错误与已知字段。 */
    void invalidJson(BusinessTool.Kind kind, String id, String parserMessage) {
        if (!enabled()) return;
        String message = parserMessage == null ? "" : parserMessage;
        if (message.startsWith("Duplicate field")) {
            String known = FIELDS.stream().filter(key -> message.startsWith("Duplicate field '" + key + "'"))
                    .findFirst().orElse("$extra");
            args(kind, id, known, "DUPLICATE_FIELD");
        } else {
            args(kind, id, "$", message.startsWith("Trailing token") ? "TRAILING_JSON" : "INVALID_JSON");
        }
    }

    /** 对已被应用或 SDK 拒绝的对象标识具体字段，字段值仍由原校验器独立决定能否执行。 */
    void rejectedShape(BusinessTool.Kind kind, String call, com.fasterxml.jackson.databind.JsonNode node) {
        if (!enabled()) return;
        if (node == null || !node.isObject()) {
            args(kind, call, "$", "EXPECTED_OBJECT");
            return;
        }
        boolean skuOnly = kind == BusinessTool.Kind.INVENTORY || kind == BusinessTool.Kind.SUPPLIER;
        boolean knowledge = kind == BusinessTool.Kind.KNOWLEDGE;
        var allowed = knowledge ? Set.of("query", "topK") : skuOnly ? Set.of("sku")
                : kind == BusinessTool.Kind.CONTRIBUTION ? Set.of("days", "sku") : Set.of("days");
        if (node.propertyStream().anyMatch(field -> !allowed.contains(field.getKey()))) args(kind, call, "$extra", "EXTRA_FIELD");
        if (!skuOnly && !knowledge) integerIssue(kind, call, "days", node.path("days"), 30);
        if (knowledge && node.has("topK")) integerIssue(kind, call, "topK", node.path("topK"), 5);
        String field = knowledge ? "query" : "sku";
        if (knowledge || skuOnly || kind == BusinessTool.Kind.CONTRIBUTION && node.has(field)) {
            var value = node.path(field);
            if (value.isMissingNode()) args(kind, call, field, "REQUIRED");
            else if (!value.isTextual()) args(kind, call, field, "EXPECTED_STRING");
            else if (knowledge) {
                String query = value.textValue().strip();
                if (query.isEmpty() || query.codePointCount(0, query.length()) > 400) {
                    args(kind, call, field, "TRIMMED_LENGTH_OUT_OF_RANGE");
                }
            } else if (!value.textValue().matches(SupplierContract.SKU_PATTERN)) args(kind, call, field, "FORMAT");
        }
    }

    private void integerIssue(BusinessTool.Kind kind, String call, String field,
                              com.fasterxml.jackson.databind.JsonNode node, int max) {
        if (node.isMissingNode()) args(kind, call, field, "REQUIRED");
        else if (!node.isIntegralNumber()) args(kind, call, field, "EXPECTED_INTEGER");
        else if (!node.canConvertToInt() || node.intValue() < 1 || node.intValue() > max) {
            args(kind, call, field, "INTEGER_OUT_OF_RANGE");
        }
    }

    private static String name(String tool) {
        if (tool == null || tool.isBlank()) return "ABSENT";
        return TOOLS.containsKey(tool) || "__fragment__".equals(tool) ? tool : "REDACTED";
    }

    private synchronized String alias(String id) {
        if (id == null) return "ABSENT";
        if (id.isEmpty()) return "EMPTY";
        if (id.isBlank()) return "BLANK";
        if (id.length() > 256) return "OVERSIZE";
        String known = aliases.get(id);
        if (known != null) return known;
        if (aliases.size() >= 32) return "ALIAS_LIMIT";
        String value = "c" + (aliases.size() + 1);
        aliases.put(id, value);
        return value;
    }

    private synchronized Integer previousDeclaration(String alias, int round) {
        Integer previous = declarationRounds.put(alias, round);
        return previous != null && previous != round ? previous : null;
    }

    private void remember(Set<String> history, String alias) {
        if (alias.startsWith("c")) history.add(alias);
    }

    private static JsonNode readArguments(String raw) {
        if (raw == null || raw.isEmpty() || raw.length() > MAX_ARGS_CHARS) return null;
        try { return JSON.readTree(raw); }
        catch (RuntimeException invalid) { return null; }
    }

    private static Map<String, Object> shape(JsonNode node) {
        if (node == null) return Map.of("type", "UNPARSED");
        if (!node.isObject()) return Map.of("type", node.getNodeType().name());
        var fields = new LinkedHashMap<String, String>();
        for (String key : FIELDS.stream().sorted().toList()) {
            if (node.has(key)) fields.put(key, type(node.get(key)));
        }
        return Map.of("type", "OBJECT", "fields", fields, "otherFields", node.size() - fields.size());
    }

    private static String type(JsonNode node) {
        return node.isIntegralNumber() ? "INTEGER" : node.getNodeType().name();
    }

    private static Map<String, Object> javaShape(Map<String, Object> input) {
        if (input == null) return Map.of("type", "ABSENT");
        var fields = new LinkedHashMap<String, String>();
        for (String key : FIELDS.stream().sorted().toList()) {
            if (input.containsKey(key)) {
                Object value = input.get(key);
                fields.put(key, value == null ? "NULL" : value instanceof String ? "STRING"
                        : value instanceof Integer || value instanceof Long || value instanceof java.math.BigInteger ? "INTEGER"
                        : value instanceof Number ? "NUMBER" : value instanceof Boolean ? "BOOLEAN"
                        : value instanceof java.util.List<?> ? "ARRAY" : "OBJECT");
            }
        }
        return Map.of("fields", fields, "otherFields", input.size() - fields.size());
    }

    private synchronized void emit(String phase, Map<String, ?> detail) {
        if (!enabled() || events > MAX_EVENTS) return;
        if (++events > MAX_EVENTS) {
            LOG.info("TOOL_PROTOCOL trace={} phase=TRACE_TRUNCATED", task);
            return;
        }
        var event = new LinkedHashMap<String, Object>(detail);
        event.putIfAbsent("round", modelRound);
        LOG.info("TOOL_PROTOCOL trace={} phase={} {}", task, phase, JSON.writeValueAsString(event));
    }

    /** 逐供应商订阅保存已声明别名和长度。实际聚合状态以上层 SDK Hook 为准。 */
    private final class Wire {
        private final int round;
        private final Set<String> declared = new HashSet<>();
        private final Map<String, Integer> characters = new HashMap<>();
        private String last = "ABSENT";
        private int frames;

        private Wire(int round) { this.round = round; }

        void frame(String raw) {
            if (!enabled() || raw == null || raw.isBlank() || frames >= MAX_EVENTS) return;
            int sequence = ++frames;
            String line = raw.startsWith("data:") ? raw.substring(5).stripLeading() : raw;
            if ("[DONE]".equals(line)) return;
            if (line.length() > MAX_WIRE_CHARS) {
                emit("WIRE_SHAPE_LIMIT", Map.of("round", round, "frame", sequence));
                return;
            }
            JsonNode root;
            try { root = JSON.readTree(line); }
            catch (RuntimeException invalid) {
                emit("WIRE_UNPARSEABLE", Map.of("round", round, "frame", sequence));
                return;
            }
            if (root == null) return;
            var choices = root.path("output").path("choices");
            for (int i = 0; i < Math.min(choices.size(), 8); i++) {
                var item = choices.path(i);
                var calls = item.path("message").path("tool_calls");
                for (int n = 0; n < Math.min(calls.size(), 16); n++) call(sequence, i, n, calls.path(n));
                String finish = item.path("finish_reason").asText("");
                if (FINISH.contains(finish)) emit("WIRE_FINISH", Map.of("round", round, "frame", sequence, "reason", finish));
            }
        }

        private void call(int sequence, int choice, int position, JsonNode call) {
            var fn = call.path("function");
            String tool = name(fn.path("name").asText(null));
            var idNode = call.path("id");
            String id = alias(idNode.asText(null));
            String key = id.startsWith("c") ? id : last;
            var arguments = fn.path("arguments");
            int length = arguments.isString() ? arguments.asText().length() : 0;
            String state;
            Integer priorRound = null;
            if (!"ABSENT".equals(tool)) {
                state = id.startsWith("c") && !declared.add(id) ? "REDECLARATION" : "DECLARATION";
                if (id.startsWith("c")) {
                    last = id;
                    priorRound = previousDeclaration(id, round);
                }
            } else if (id.startsWith("c")) {
                state = declared.contains(id) ? "EXPLICIT_CONTINUATION" : "UNDECLARED_ID";
            } else {
                state = "ABSENT".equals(last) ? "ORPHAN_CONTINUATION" : "IMPLICIT_CONTINUATION";
            }
            var data = new LinkedHashMap<String, Object>();
            data.put("round", round);
            data.put("frame", sequence);
            data.put("choice", choice);
            data.put("position", position);
            data.put("tool", tool);
            data.put("call", id);
            data.put("idType", idNode.getNodeType().name());
            data.put("observedTarget", key);
            data.put("sequenceState", state);
            if (priorRound != null) data.put("priorDeclarationRound", priorRound);
            data.put("argumentType", arguments.getNodeType().name());
            data.put("fragmentChars", length);
            data.put("seenChars", characters.merge(key, length, Integer::sum));
            data.put("shape", shape(arguments.isString() ? readArguments(arguments.asText()) : arguments));
            emit("WIRE_TOOL", data);
        }

        void end(String signal) { emit("WIRE_END", Map.of("round", round, "signal", signal, "frames", frames)); }
    }
}
