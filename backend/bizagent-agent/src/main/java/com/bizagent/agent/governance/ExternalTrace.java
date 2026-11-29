package com.bizagent.agent.governance;

import com.bizagent.common.telemetry.AiTelemetry;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.IdGenerator;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static io.opentelemetry.api.common.AttributeKey.stringKey;

/** 只从可信应用 Trace 导出有限维度。数据库仍保存权威审计，外部导出可独立失败。 */
@Component
@Profile("local & !demo & !prod & !production")
final class ExternalTrace {
    private static final Logger LOG = LoggerFactory.getLogger(ExternalTrace.class);
    private static final Set<String> STAGES = Set.of("REQUEST", "RESPONSE", "ROUTE", "BUDGET", "MODEL", "FALLBACK", "TOOL", "MCP_TOOL",
            "RAG", "RAG_PHASE", "RAG_INGEST", "INGEST_ENQUEUE", "INGEST_EMBEDDING", "INGEST_RETRY", "INGEST_FAILED", "MQ_SEND", "MQ_CONSUME",
            "EVIDENCE", "GENERATIVE_UI", "SSE_DELIVERY", "APPROVAL", "EXECUTION");
    private static final Set<String> LABELS = Set.of("querySalesStatistics", "queryInventory", "querySalesTrend", "querySkuContribution",
            "searchKnowledge", "querySupplierLeadTime", "INGEST", "DEAD", "ROCKETMQ", "DATABASE", "PDF", "TEST_128", "QWEN3_V4_1024",
            "PREVIEW", "SUBMIT", "DECIDE", "RECONCILE", "WRITE_TRANSACTION", "SUBSCRIBE", "BIND", "DEBUG", "SEARCH",
            "dense", "keyword", "fusion", "rewrite", "rerank", "embedding", "DENSE", "KEYWORD", "RRF", "REWRITE", "RERANK", "EMBEDDING", "CHAT");
    private static final Set<String> ERROR = Set.of("FAILED", "TIMED_OUT", "DENIED", "INTERRUPTED", "RETRY", "DEGRADED", "UNAVAILABLE");
    private final ThreadLocal<SpanContext> forcedRoot = new ThreadLocal<>();
    private final SdkTracerProvider provider;
    private final Tracer tracer;

    ExternalTrace(Environment config) {
        String endpoint = config.getProperty("bizagent.trace.otlp-endpoint", "");
        provider = endpoint.isBlank() ? null : start(endpoint, config.acceptsProfiles(Profiles.of("compose")));
        tracer = provider == null ? null : provider.get("com.bizagent.trace");
    }

    /** 共享持久业务 UUID 的跨度，跨线程、重连和 MQ 恢复都可关联到同一根。 */
    void stage(AiTelemetry.Context trace, String stage, String label, Instant start, String state, String reason,
               AiTelemetry.Tokens tokens) {
        if (tracer == null || stage == null || !STAGES.contains(stage)) return;
        safely(() -> {
            var parent = root(trace);
            var kind = switch (stage) {
                case "REQUEST" -> SpanKind.SERVER;
                case "MCP_TOOL", "MODEL" -> SpanKind.CLIENT;
                case "MQ_SEND" -> SpanKind.PRODUCER;
                case "MQ_CONSUME" -> SpanKind.CONSUMER;
                default -> SpanKind.INTERNAL;
            };
            var builder = tracer.spanBuilder(stage).setParent(Context.root().with(Span.wrap(parent)))
                    .setSpanKind(kind).setStartTimestamp(start);
            if (label != null && LABELS.contains(label)) builder.setAttribute("bizagent.operation", label);
            if ("MODEL".equals(stage) && label != null) {
                var model = label.split("/", 2);
                if (model.length == 2 && LABELS.contains(model[0]) && model[1].matches("(?:qwen|deepseek|bizagent|text-embedding)-[A-Za-z0-9._-]{1,72}")) {
                    builder.setAttribute("gen_ai.operation.name", model[0]);
                    builder.setAttribute("gen_ai.request.model", model[1]);
                }
                if (tokens != null) {
                    if (tokens.input() != null) builder.setAttribute("gen_ai.usage.input_tokens", tokens.input().longValue());
                    if (tokens.output() != null) builder.setAttribute("gen_ai.usage.output_tokens", tokens.output().longValue());
                    if (tokens.cached() != null) builder.setAttribute("bizagent.usage.cached_tokens", tokens.cached().longValue());
                }
            }
            finish(builder.startSpan(), state, reason);
        });
    }

    /** 仅在内部任务成功提交终态时导出根跨度。跨度编号在重启前后确定一致。 */
    void complete(AiTelemetry.Context trace, String origin, String state, Instant start) {
        if (tracer == null) return;
        safely(() -> {
            forcedRoot.set(root(trace));
            Span span;
            try {
                span = tracer.spanBuilder("bizagent." + code(origin)).setNoParent().setStartTimestamp(start).startSpan();
            } finally {
                forcedRoot.remove();
            }
            finish(span, state, null);
        });
    }

    /** 允许本机 HTTP、容器私网 Jaeger 及部署 HTTPS 标准路由。 */
    private SdkTracerProvider start(String address, boolean compose) {
        try {
            var endpoint = URI.create(address);
            boolean allowed = endpoint.getHost() != null && endpoint.getUserInfo() == null && endpoint.getQuery() == null
                    && endpoint.getFragment() == null && "/v1/traces".equals(endpoint.getPath())
                    && ("https".equals(endpoint.getScheme()) || "http".equals(endpoint.getScheme()) && "127.0.0.1".equals(endpoint.getHost())
                    || compose && "http://jaeger:4318/v1/traces".equals(address));
            if (!allowed) throw new IllegalArgumentException("Invalid OTLP endpoint");
            var exporter = OtlpHttpSpanExporter.builder().setEndpoint(address).setTimeout(Duration.ofSeconds(2)).build();
            var batch = BatchSpanProcessor.builder(exporter).setMaxQueueSize(512).setMaxExportBatchSize(64)
                    .setScheduleDelay(Duration.ofMillis(400)).setExporterTimeout(Duration.ofSeconds(3)).build();
            return SdkTracerProvider.builder().setResource(Resource.create(Attributes.of(stringKey("service.name"), "bizagent-ai")))
                    .setIdGenerator(traceIds()).addSpanProcessor(batch).build();
        } catch (RuntimeException failed) {
            LOG.warn("OTLP configuration unavailable type={}", failed.getClass().getSimpleName());
            return null;
        }
    }

    /** 只在创建根跨度时分别使用持久 UUID 和其高位值，所有子跨度仍使用 SDK 随机编号。 */
    private IdGenerator traceIds() {
        var random = IdGenerator.random();
        return new IdGenerator() {
            @Override public String generateSpanId() {
                var root = forcedRoot.get();
                return root == null ? random.generateSpanId() : root.getSpanId();
            }
            @Override public String generateTraceId() {
                var root = forcedRoot.get();
                return root == null ? random.generateTraceId() : root.getTraceId();
            }
        };
    }

    private SpanContext root(AiTelemetry.Context trace) {
        String id = java.util.UUID.fromString(trace.traceId()).toString().replace("-", "");
        return SpanContext.createFromRemoteParent(id, id.substring(0, 16), TraceFlags.getSampled(), TraceState.getDefault());
    }

    /** 拒绝动态正文，只挂载应用阶段和原因枚举。 */
    private static String code(String value) {
        return value != null && value.matches("[A-Z][A-Z0-9_]{0,59}") ? value : "UNKNOWN";
    }

    private void finish(Span span, String state, String reason) {
        String result = code(state);
        span.setAttribute("bizagent.result", result);
        if (reason != null) span.setAttribute("bizagent.reason", code(reason));
        span.setStatus(ERROR.contains(result) ? StatusCode.ERROR : StatusCode.OK);
        span.end();
    }

    private void safely(Runnable run) {
        try { run.run(); } catch (RuntimeException failed) {
            LOG.warn("OTLP span skipped type={}", failed.getClass().getSimpleName());
        }
    }

    @PreDestroy
    void close() {
        if (provider != null) provider.shutdown().join(3, TimeUnit.SECONDS);
    }
}
