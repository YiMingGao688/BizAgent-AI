package com.bizagent.bootstrap.mcp;

import com.bizagent.agent.mcp.SupplierContract;
import io.agentscope.core.tool.mcp.McpClientBuilder;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 用真实 Streamable HTTP 握手和工具调用验证协议边界。 */
class SupplierMcpServerTest {
    private static final String TEST_TOKEN = "supplier-test-credentials-not-for-deployment";

    @Test
    void actualSpecDiscoveryAndScopePartitionKeepSameSkuSeparate() throws Exception {
        try (var server = SupplierMcpServer.open(0, TEST_TOKEN)) {
            var endpoint = "http://127.0.0.1:" + server.port() + "/mcp";
            var client = McpClientBuilder.create("supplier-test").streamableHttpTransport(endpoint)
                    .header(SupplierContract.TOKEN_HEADER, TEST_TOKEN).protocolVersions("2025-06-18")
                    .timeout(Duration.ofSeconds(3)).initializationTimeout(Duration.ofSeconds(3)).buildAsync().block();
            assertNotNull(client);
            try {
                client.initialize().block();
                var discovered = client.listTools().block();
                assertEquals(1, discovered.size());
                assertTrue(SupplierContract.matches(discovered.getFirst()));
                assertEquals(5, value(client.callTool(SupplierContract.TOOL, arguments(1, 11)).block(), "leadTimeDays"));
                assertEquals(2, value(client.callTool(SupplierContract.TOOL, arguments(1, 12)).block(), "leadTimeDays"));
                assertEquals(9, value(client.callTool(SupplierContract.TOOL, arguments(2, 21)).block(), "leadTimeDays"));
                assertEquals("EMPTY", value(client.callTool(SupplierContract.TOOL, arguments(1, 21)).block(), "status"));
                assertThrows(RuntimeException.class, () -> client.callTool("createOrder", arguments(1, 11)).block());
            } finally {
                client.close();
            }
        }
    }

    @Test
    void originAndProtocolTokenAreCheckedBeforeHandshake() throws Exception {
        try (var server = SupplierMcpServer.open(0, TEST_TOKEN); var client = HttpClient.newHttpClient()) {
            var uri = URI.create("http://127.0.0.1:" + server.port() + "/mcp");
            var noToken = HttpRequest.newBuilder(uri).POST(HttpRequest.BodyPublishers.noBody()).build();
            var browser = HttpRequest.newBuilder(uri).header("Origin", "https://example.test")
                    .header(SupplierContract.TOKEN_HEADER, TEST_TOKEN).POST(HttpRequest.BodyPublishers.noBody()).build();
            assertEquals(401, client.send(noToken, HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals(403, client.send(browser, HttpResponse.BodyHandlers.discarding()).statusCode());
        }
    }

    private static Map<String, Object> arguments(long tenant, long shop) {
        return Map.of("tenantId", tenant, "shopId", shop, "sku", "SKU-A");
    }

    private Object value(McpSchema.CallToolResult result, String key) {
        assertEquals(Boolean.FALSE, result.isError());
        return ((Map<?, ?>) result.structuredContent()).get(key);
    }
}
