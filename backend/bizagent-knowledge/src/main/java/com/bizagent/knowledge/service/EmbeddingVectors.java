package com.bizagent.knowledge.service;

import com.bizagent.common.telemetry.AiTelemetry;
import com.bizagent.common.telemetry.AiTraceScope;
import com.bizagent.knowledge.api.KnowledgeQueryRewriter.ModelCall;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.concurrent.TimeUnit;

/** Qwen3-Embedding 调用门槛。测试向量使用专有空间，绝不与真实向量混用。 */
@Component
@Profile("local & !demo & !prod & !production")
final class EmbeddingVectors {
    private static final Logger LOG = LoggerFactory.getLogger(EmbeddingVectors.class);
    static final int BATCH = 10;
    static final String TEST = "TEST_128";
    static final String QWEN = "QWEN3_V4_1024";
    private static final String MODEL = "text-embedding-v4";
    private static final String PATH = "/api/v1/services/embeddings/text-embedding/text-embedding";
    private final JsonMapper json;
    private final AiTelemetry telemetry;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final String space;
    private final URI endpoint;
    private final String key;
    private final AtomicInteger remaining;

    EmbeddingVectors(Environment env, JsonMapper json, AiTelemetry telemetry) {
        this.json = json;
        this.telemetry = telemetry;
        space = switch (env.getProperty("bizagent.knowledge.embedding.mode", "off")) {
            case "test" -> TEST;
            case "qwen" -> QWEN;
            default -> null;
        };
        endpoint = workspaceEndpoint(env, List.of("cn-beijing", "cn-hongkong", "ap-southeast-1"), PATH);
        key = env.getProperty("DASHSCOPE_API_KEY", "");
        remaining = new AtomicInteger(Math.max(0,
                env.getProperty("bizagent.knowledge.embedding.request-limit", Integer.class, 0)));
    }

    String space() { return space; }

    /** 只允许百炼工作空间的官方地域域名和调用方固定接口路径。 */
    static URI workspaceEndpoint(Environment env, List<String> regions, String path) {
        String workspace = env.getProperty("bizagent.knowledge.embedding.workspace", "");
        String region = env.getProperty("bizagent.knowledge.embedding.region", "");
        return workspace.matches("[a-z0-9][a-z0-9-]{2,63}") && regions.contains(region)
                ? URI.create("https://" + workspace + "." + region + ".maas.aliyuncs.com" + path) : null;
    }

    static int dimensions(String space) {
        if (TEST.equals(space)) return 128;
        if (QWEN.equals(space)) return 1024;
        throw new KnowledgeUnavailable("EMBEDDING_UNCONFIGURED");
    }

    /** 预算在发出每次请求前领取，超时或上游报错仍计入实际尝试次数。 */
    List<List<Float>> encode(List<String> texts, boolean query) {
        return encode(texts, query, ignored -> {});
    }

    /** 检索调试只统计获准发送的真实请求，测试向量不会产生供应商用量。 */
    List<List<Float>> encode(List<String> texts, boolean query, Consumer<ModelCall> usage) {
        return encode(texts, query, usage, () -> {});
    }

    /** 发出付费请求前执行调用方的业务栅栏。测试向量不经过付费路径。 */
    List<List<Float>> encode(List<String> texts, boolean query, Consumer<ModelCall> usage, Runnable beforeSend) {
        if (texts.isEmpty() || texts.size() > BATCH) throw new IllegalArgumentException("Embedding batch size");
        if (TEST.equals(space)) return texts.stream().map(this::testVector).toList();
        if (!QWEN.equals(space) || endpoint == null || key.isBlank()) {
            throw new KnowledgeUnavailable("EMBEDDING_UNCONFIGURED");
        }
        var payload = Map.of("model", MODEL, "input", Map.of("texts", texts),
                "parameters", Map.of("dimension", dimensions(space), "output_type", "dense",
                        "text_type", query ? "query" : "document"));
        String bodyText = json.writeValueAsString(payload);
        var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(15))
                .header("Authorization", "Bearer " + key).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(bodyText)).build();
        AiTelemetry.Ticket ticket;
        try {
            ticket = telemetry.reserve(AiTraceScope.current(), AiTelemetry.Kind.EMBEDDING, MODEL,
                    bodyText.getBytes(StandardCharsets.UTF_8).length, 0);
        } catch (AiTelemetry.BudgetExceeded exceeded) {
            throw new KnowledgeUnavailable("EMBEDDING_BUDGET_EXHAUSTED");
        }
        if (remaining.getAndUpdate(n -> n > 0 ? n - 1 : 0) <= 0) {
            ticket.finish(null, "NOT_SENT", "PROVIDER_CALL_LIMIT");
            throw new KnowledgeUnavailable("EMBEDDING_BUDGET_EXHAUSTED");
        }
        try {
            beforeSend.run();
        } catch (RuntimeException denied) {
            remaining.incrementAndGet();
            ticket.finish(null, "NOT_SENT", "INGEST_FENCE_REJECTED");
            throw denied;
        }
        long start = System.nanoTime();
        Integer tokens = null;
        String outcome = "FAILED";
        String reason = "EMBEDDING_PROVIDER_FAILED";
        try {
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                reason = "HTTP_" + response.statusCode();
                logProviderError(response);
                if (response.statusCode() == 429) throw new KnowledgeUnavailable("EMBEDDING_RATE_LIMITED");
                if (response.statusCode() >= 500) throw new KnowledgeUnavailable("EMBEDDING_PROVIDER_TRANSIENT");
                throw new KnowledgeUnavailable("EMBEDDING_PROVIDER_FAILED");
            }
            var body = json.readTree(response.body());
            var count = body.path("usage").path("total_tokens");
            if (count.isIntegralNumber() && count.canConvertToInt() && count.asInt() >= 0) tokens = count.asInt();
            reason = "EMBEDDING_VECTOR_SHAPE";
            var results = new ArrayList<List<Float>>(Collections.nCopies(texts.size(), null));
            for (var item : body.path("output").path("embeddings")) {
                var slot = item.path("text_index");
                int index = slot.isIntegralNumber() ? slot.asInt() : -1;
                var vector = item.path("embedding");
                if (index < 0 || index >= texts.size() || results.get(index) != null
                        || !vector.isArray() || vector.size() != dimensions(space)) {
                    throw new KnowledgeUnavailable("EMBEDDING_VECTOR_SHAPE");
                }
                var values = new ArrayList<Float>(vector.size());
                for (var number : vector) {
                    float value = number.isNumber() ? (float) number.asDouble() : Float.NaN;
                    if (!Float.isFinite(value)) throw new KnowledgeUnavailable("EMBEDDING_VECTOR_SHAPE");
                    values.add(value);
                }
                if (values.stream().allMatch(value -> value == 0)) throw new KnowledgeUnavailable("EMBEDDING_VECTOR_SHAPE");
                results.set(index, List.copyOf(values));
            }
            if (results.stream().anyMatch(java.util.Objects::isNull)) throw new KnowledgeUnavailable("EMBEDDING_VECTOR_SHAPE");
            String id = body.path("request_id").asText("");
            outcome = "OK";
            reason = null;
            LOG.info("知识向量请求 model={} items={} query={} requestId={} tokens={}", MODEL, texts.size(), query,
                    id.matches("[A-Za-z0-9_-]{1,80}") ? id : "-", tokens);
            return List.copyOf(results);
        } catch (InterruptedException cancelled) {
            outcome = "CANCELLED";
            reason = "EMBEDDING_INTERRUPTED";
            Thread.currentThread().interrupt();
            throw new KnowledgeUnavailable("EMBEDDING_INTERRUPTED");
        } catch (HttpTimeoutException timeout) {
            reason = "EMBEDDING_TIMEOUT";
            throw new KnowledgeUnavailable(reason);
        } catch (IOException unavailable) {
            LOG.info("知识向量请求传输失败 model={} type={}", MODEL, unavailable.getClass().getSimpleName());
            throw new KnowledgeUnavailable("EMBEDDING_PROVIDER_FAILED");
        } catch (tools.jackson.core.JacksonException invalid) {
            throw new KnowledgeUnavailable("EMBEDDING_VECTOR_SHAPE");
        } finally {
            ticket.finish(new AiTelemetry.Tokens(tokens, 0, null), outcome, reason);
            usage.accept(new ModelCall("embedding", MODEL, tokens, null, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start), outcome));
        }
    }

    /** 上游失败仅记录 HTTP 状态和有限长度的错误码，避免回显凭据、正文或服务响应。 */
    private void logProviderError(HttpResponse<String> response) {
        String code = "-";
        try {
            String candidate = json.readTree(response.body()).path("code").asText("");
            if (candidate.matches("[A-Za-z][A-Za-z0-9_.-]{0,63}")) code = candidate;
        } catch (tools.jackson.core.JacksonException ignored) {
            // 代理也可能返回非 JSON 响应，此时只记录状态。
        }
        LOG.info("知识向量请求失败 model={} status={} code={}", MODEL, response.statusCode(), code);
    }

    /** 用固定的字符二元组生成本机测试向量，只验证 Milvus 和授权链路。 */
    private List<Float> testVector(String text) {
        int size = dimensions(TEST);
        var values = new Float[size];
        Arrays.fill(values, 0f);
        int[] points = text.toLowerCase(Locale.ROOT).codePoints().filter(Character::isLetterOrDigit).toArray();
        if (points.length == 0) values[0] = 1f;
        else if (points.length == 1) values[Math.floorMod(points[0], size)] = 1f;
        for (int i = 1; i < points.length; i++) {
            int slot = Math.floorMod(points[i - 1] * 16777619 ^ points[i], size);
            values[slot] += 1f;
        }
        return List.of(values);
    }
}
