package com.bizagent.knowledge.service;

import com.bizagent.common.telemetry.AiTelemetry;
import com.bizagent.common.telemetry.AiTraceScope;
import com.bizagent.knowledge.api.KnowledgeQueryRewriter.ModelCall;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** 百炼重排仅收到已复核的候选摘要。响应只能改变候选顺序和分数。 */
@Component
@Profile("local & !demo & !prod & !production")
final class KnowledgeReranker {
    static final String MODEL = "qwen3-rerank";
    private final JsonMapper json;
    private final AiTelemetry telemetry;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final boolean enabled;
    private final URI endpoint;
    private final String key;
    private final AtomicInteger remaining;

    KnowledgeReranker(Environment environment, JsonMapper json, AiTelemetry telemetry) {
        this.json = json;
        this.telemetry = telemetry;
        enabled = "qwen".equals(environment.getProperty("bizagent.knowledge.rerank.mode", "off"));
        endpoint = EmbeddingVectors.workspaceEndpoint(environment, List.of("cn-beijing", "ap-southeast-1"),
                "/api/v1/services/rerank/text-rerank/text-rerank");
        key = environment.getProperty("DASHSCOPE_API_KEY", "");
        remaining = new AtomicInteger(Math.max(0, environment.getProperty("bizagent.knowledge.rerank.request-limit", Integer.class, 0)));
    }

    /** 每次请求只领取一次独立预算。上游失败不重试，调用方保留已核验的融合结果。 */
    List<Score> rerank(String question, List<String> documents, Consumer<ModelCall> usage) {
        if (!enabled) throw new KnowledgeUnavailable("RERANK_DISABLED");
        if (endpoint == null || key.isBlank()) throw new KnowledgeUnavailable("RERANK_UNCONFIGURED");
        var payload = Map.of("model", MODEL, "input", Map.of("query", question, "documents", documents),
                "parameters", Map.of("top_n", documents.size(), "return_documents", false));
        String bodyText = json.writeValueAsString(payload);
        var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(8))
                .header("Authorization", "Bearer " + key).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(bodyText)).build();
        AiTelemetry.Ticket ticket;
        try {
            // 查询与每篇候选配对，独立计入输入预占。
            int upper = bodyText.getBytes(StandardCharsets.UTF_8).length
                    + documents.size() * (question.getBytes(StandardCharsets.UTF_8).length + 64);
            ticket = telemetry.reserve(AiTraceScope.current(), AiTelemetry.Kind.RERANK, MODEL, upper, 0);
        } catch (AiTelemetry.BudgetExceeded exceeded) {
            throw new KnowledgeUnavailable("RERANK_BUDGET_EXHAUSTED");
        }
        if (remaining.getAndUpdate(left -> Math.max(0, left - 1)) <= 0) {
            ticket.finish(null, "NOT_SENT", "PROVIDER_CALL_LIMIT");
            throw new KnowledgeUnavailable("RERANK_BUDGET_EXHAUSTED");
        }
        Integer tokens = null;
        String outcome = "FAILED";
        String reason = "RERANK_PROVIDER_FAILED";
        long start = System.nanoTime();
        try {
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                reason = "RERANK_HTTP_" + response.statusCode();
                throw new KnowledgeUnavailable(reason);
            }
            var body = json.readTree(response.body());
            var count = body.path("usage").path("total_tokens");
            if (count.isIntegralNumber() && count.canConvertToInt() && count.asInt() >= 0) tokens = count.asInt();
            reason = "RERANK_INVALID_RESULTS";
            var scores = verifiedScores(body.path("output").path("results"), documents.size());
            outcome = "OK";
            reason = null;
            return scores;
        } catch (InterruptedException cancelled) {
            outcome = "CANCELLED";
            reason = "RERANK_INTERRUPTED";
            Thread.currentThread().interrupt();
            throw new KnowledgeUnavailable("RERANK_INTERRUPTED");
        } catch (IOException | tools.jackson.core.JacksonException invalid) {
            throw new KnowledgeUnavailable("RERANK_PROVIDER_FAILED");
        } finally {
            ticket.finish(new AiTelemetry.Tokens(tokens, 0, null), outcome, reason);
            usage.accept(new ModelCall("rerank", MODEL, tokens, null, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start), outcome));
        }
    }

    /** 分数及数组下标必须足以唯一映射回全部候选。忽略供应商额外返回的原文。 */
    static List<Score> verifiedScores(JsonNode results, int expected) {
        if (!results.isArray() || results.size() != expected) throw new KnowledgeUnavailable("RERANK_INVALID_RESULTS");
        var seen = new HashSet<Integer>();
        var scores = new ArrayList<Score>(expected);
        for (var item : results) {
            var index = item.path("index");
            var value = item.path("relevance_score");
            double score = value.isNumber() ? value.asDouble() : Double.NaN;
            if (!index.isIntegralNumber() || !index.canConvertToInt() || index.asInt() < 0 || index.asInt() >= expected
                    || !seen.add(index.asInt()) || !Double.isFinite(score) || score < 0 || score > 1) {
                throw new KnowledgeUnavailable("RERANK_INVALID_RESULTS");
            }
            scores.add(new Score(index.asInt(), (float) score));
        }
        return scores.stream().sorted(Comparator.comparingDouble(Score::value).reversed().thenComparingInt(Score::index)).toList();
    }

    /** @param index 输入候选下标
     *  @param value 百炼在本次请求内返回的相关性分数
     */
    record Score(int index, float value) {}
}
