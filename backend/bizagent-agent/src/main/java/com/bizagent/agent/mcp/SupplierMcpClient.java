package com.bizagent.agent.mcp;

import com.bizagent.agent.dto.AgentAnswer.SupplierQuote;
import com.bizagent.agent.dto.AgentAnswer.SupplierStatus;
import com.bizagent.iam.api.IamSession;
import io.agentscope.core.tool.mcp.McpClientBuilder;
import io.agentscope.core.tool.mcp.McpClientWrapper;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeoutException;

import static com.bizagent.agent.mcp.SupplierContract.*;

/** 仅连接部署配置的本机供应商 MCP。每次调用释放专属会话，不缓存租户数据。 */
@Component
@Profile("local & !demo & !prod & !production")
public final class SupplierMcpClient {
    private final String endpoint;
    private final String token;
    private final JsonMapper json;
    private final Duration timeout;

    SupplierMcpClient(Environment env, JsonMapper json) {
        String address = env.getProperty("bizagent.mcp.supplier.endpoint", "");
        String secret = env.getProperty("bizagent.mcp.supplier.token", "");
        boolean compose = env.acceptsProfiles(Profiles.of("compose"));
        boolean allowed = compose ? "http://supplier:18787/mcp".equals(address)
                : address.matches("http://127[.]0[.]0[.]1:[1-9][0-9]{3,4}/mcp") && java.net.URI.create(address).getPort() <= 65535;
        if (!address.isEmpty() && (!allowed || !secret.matches("[A-Za-z0-9_-]{32,128}"))) {
            throw new IllegalArgumentException("Invalid supplier MCP configuration");
        }
        endpoint = address;
        token = secret;
        this.json = json;
        timeout = Duration.ofMillis(Math.clamp(env.getProperty("bizagent.mcp.supplier.timeout-ms", Long.class, 3000L), 500, 5000));
    }

    public boolean enabled() { return !endpoint.isEmpty(); }

    /**
     * 在调用者已复核的店铺中查询单品。握手、发现和工具调用共用时限，取消时清理连接。
     * @param shop 服务端 IAM 当前范围
     * @param sku 已独立校验的业务编码
     * @return 已投影的模拟供货数据或固定降级原因，未传递外部自由文本
     */
    public Mono<Lookup> query(IamSession.Shop shop, String sku) {
        if (!enabled() || sku == null || !sku.matches(SKU_PATTERN)) return Mono.just(unavailable(sku, "MCP_DISABLED"));
        var builder = McpClientBuilder.create("bizagent-supplier")
                .streamableHttpTransport(endpoint).header(TOKEN_HEADER, token).propagateMeta(false)
                .protocolVersions("2025-06-18").timeout(timeout).initializationTimeout(timeout)
                .customizeStreamableHttpClient(http -> http.followRedirects(java.net.http.HttpClient.Redirect.NEVER)
                        .connectTimeout(timeout));
        return Mono.usingWhen(builder.buildAsync(), client -> client.initialize().then(Mono.defer(client::listTools))
                        .flatMap(tools -> {
                            var matching = tools.stream().filter(tool -> TOOL.equals(tool.name())).limit(2).toList();
                            if (matching.size() != 1 || !matches(matching.getFirst())) {
                                return Mono.just(unavailable(sku, "MCP_SCHEMA_REJECTED"));
                            }
                            return client.callTool(TOOL, Map.of("sku", sku, "tenantId", shop.tenantId(), "shopId", shop.id()))
                                    .map(result -> validate(result, shop, sku));
                        }), this::close)
                .timeout(timeout)
                .onErrorResume(TimeoutException.class, ignored -> Mono.just(unavailable(sku, "MCP_TIMEOUT")))
                .onErrorResume(ignored -> Mono.just(unavailable(sku, "MCP_UNAVAILABLE")));
    }

    /** 严格校验协议回执的范围、版本、字段和单位，只保留受控的结构化字段。 */
    Lookup validate(McpSchema.CallToolResult result, IamSession.Shop shop, String sku) {
        if (!Boolean.FALSE.equals(result.isError()) || !(result.structuredContent() instanceof Map<?, ?>)) {
            return unavailable(sku, "MCP_RESULT_REJECTED");
        }
        var object = json.valueToTree(result.structuredContent());
        var resultSku = object.path("sku");
        var tenant = object.path("tenantId");
        var store = object.path("shopId");
        if (!resultSku.isString() || !sku.equals(resultSku.asText()) || !SOURCE.equals(object.path("source").asText())
                || !tenant.isIntegralNumber() || !tenant.canConvertToLong() || tenant.asLong() != shop.tenantId()
                || !store.isIntegralNumber() || !store.canConvertToLong() || store.asLong() != shop.id()) {
            return unavailable(sku, "MCP_RESULT_REJECTED");
        }
        String status = object.path("status").asText();
        if (object.size() == 5 && "EMPTY".equals(status)) {
            return new Lookup(new SupplierQuote(SupplierStatus.EMPTY, SOURCE, sku, null, null, null), null);
        }
        var supplier = object.path("supplierCode");
        var days = object.path("leadTimeDays");
        var capacity = object.path("weeklyCapacity");
        if (object.size() != 8 || !"AVAILABLE".equals(status) || !supplier.isString()
                || !supplier.asText().matches("SIM-[A-Z0-9-]{1,20}")
                || !days.isIntegralNumber() || !days.canConvertToInt() || days.asInt() < 1 || days.asInt() > 90
                || !capacity.isIntegralNumber() || !capacity.canConvertToInt() || capacity.asInt() < 0 || capacity.asInt() > 100_000) {
            return unavailable(sku, "MCP_RESULT_REJECTED");
        }
        return new Lookup(new SupplierQuote(SupplierStatus.AVAILABLE, SOURCE, sku, supplier.asText(), days.asInt(), capacity.asInt()), null);
    }

    /** SDK 的 close 阻塞，移到专用弹性调度器；取消订阅同样走资源释放。 */
    private Mono<Void> close(McpClientWrapper client) {
        return Mono.<Void>fromRunnable(client::close).subscribeOn(Schedulers.boundedElastic())
                .timeout(Duration.ofSeconds(2)).onErrorResume(ignored -> Mono.empty());
    }

    private Lookup unavailable(String sku, String reason) {
        return new Lookup(new SupplierQuote(SupplierStatus.UNAVAILABLE, SOURCE, sku, null, null, null), reason);
    }

    /** @param quote 仅包含受控字段的投影
     *  @param reason 供遥测使用的应用固定失败码，成功时为空
     */
    public record Lookup(SupplierQuote quote, String reason) {}
}
