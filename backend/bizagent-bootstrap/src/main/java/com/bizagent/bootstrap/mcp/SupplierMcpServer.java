package com.bizagent.bootstrap.mcp;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import io.modelcontextprotocol.json.jackson.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.catalina.startup.Tomcat;
import org.apache.tomcat.util.descriptor.web.FilterDef;
import org.apache.tomcat.util.descriptor.web.FilterMap;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static com.bizagent.agent.mcp.SupplierContract.*;

/** 单独启动的只读模拟供应商服务。固定样本按租户、店铺和 SKU 分区。 */
public final class SupplierMcpServer {
    private static final Map<FixtureKey, Fixture> DATA = Map.of(
            new FixtureKey(1, 11, "SKU-A"), new Fixture("SIM-ATLAS-01", 5, 240),
            new FixtureKey(1, 11, "SKU-B"), new Fixture("SIM-ATLAS-02", 2, 140),
            new FixtureKey(1, 12, "SKU-A"), new Fixture("SIM-ATLAS-12", 2, 90),
            new FixtureKey(2, 21, "SKU-A"), new Fixture("SIM-BOREAL-01", 9, 80),
            new FixtureKey(2, 22, "SKU-A"), new Fixture("SIM-BOREAL-22", 4, 160));

    private SupplierMcpServer() {}

    /** 独立入口只读取专用 MCP 令牌，启动脚本仅传入所需环境变量。 */
    public static void main(String[] args) throws Exception {
        int port = args.length == 0 ? 18787 : Integer.parseInt(args[0]);
        var instance = open(port, System.getenv("BIZAGENT_MCP_SUPPLIER_TOKEN"), args.length == 2 && "--container".equals(args[1]));
        Runtime.getRuntime().addShutdownHook(new Thread(instance::close, "supplier-mcp-close"));
        instance.tomcat().getServer().await();
    }

    /** 建立真正的 Streamable HTTP 服务，测试可用端口 0 绑定临时端口。 */
    public static Instance open(int port, String token) throws Exception {
        return open(port, token, false);
    }

    /** 容器只连接部署私网。两种启动方式都要求专用令牌，拒绝浏览器 Origin。 */
    private static Instance open(int port, String token, boolean container) throws Exception {
        if (port != 0 && (port < 1024 || port > 65535)) throw new IllegalArgumentException("Invalid MCP port");
        if (token == null || !token.matches("[A-Za-z0-9_-]{32,128}")) throw new IllegalArgumentException("Missing MCP token");
        var mapper = new JacksonMcpJsonMapper(JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());
        var transport = HttpServletStreamableServerTransportProvider.builder().jsonMapper(mapper).mcpEndpoint("/mcp").build();
        var tool = McpSchema.Tool.builder().name(TOOL).description("模拟供应商交付周期及每周供应能力")
                .annotations(new McpSchema.ToolAnnotations("模拟供应商", true, false, true, false, false))
                .inputSchema(inputSchema()).build();
        var server = McpServer.sync(transport).jsonMapper(mapper).serverInfo("bizagent-simulated-supplier", "1.0.0")
                .capabilities(McpSchema.ServerCapabilities.builder().tools(false).build())
                .toolCall(tool, (exchange, request) -> query(request.arguments())).build();

        var base = Files.createTempDirectory("bizagent-supplier-mcp-");
        var tomcat = new Tomcat();
        tomcat.setBaseDir(base.toString());
        tomcat.setPort(port);
        var connector = tomcat.getConnector();
        connector.setProperty("address", container ? "0.0.0.0" : "127.0.0.1");
        connector.setProperty("maxThreads", "8");
        connector.setProperty("maxConnections", "32");
        var context = tomcat.addContext("", base.toString());
        Tomcat.addServlet(context, "supplier-mcp", transport).setAsyncSupported(true);
        context.addServletMappingDecoded("/mcp", "supplier-mcp");
        Tomcat.addServlet(context, "health", new HttpServlet() {
            @Override protected void doGet(HttpServletRequest request, HttpServletResponse response) {
                response.setStatus(204);
            }
        });
        context.addServletMappingDecoded("/health", "health");
        var guard = new FilterDef();
        guard.setFilterName("mcp-boundary");
        guard.setAsyncSupported("true");
        guard.setFilter(gate(token, container));
        context.addFilterDef(guard);
        var mapping = new FilterMap();
        mapping.setFilterName(guard.getFilterName());
        mapping.addURLPattern("/mcp");
        context.addFilterMap(mapping);
        var instance = new Instance(tomcat, server, base);
        try {
            tomcat.start();
            if (connector.getLocalPort() < 1) throw new IllegalStateException("MCP listener did not start");
            return instance;
        } catch (Exception failed) {
            instance.close();
            throw failed;
        }
    }

    /** 校验专用令牌和浏览器 Origin，本机模式额外要求远地址为回环。 */
    private static Filter gate(String token, boolean container) {
        byte[] expected = token.getBytes(StandardCharsets.US_ASCII);
        return (raw, output, next) -> {
            var request = (HttpServletRequest) raw;
            var response = (HttpServletResponse) output;
            String supplied = request.getHeader(TOKEN_HEADER);
            if (request.getHeader("Origin") != null || !container && !"127.0.0.1".equals(request.getRemoteAddr())) {
                response.setStatus(403);
            } else if (supplied == null || supplied.length() > 128
                    || !MessageDigest.isEqual(expected, supplied.getBytes(StandardCharsets.US_ASCII))) {
                response.setStatus(401);
            } else if (request.getContentLengthLong() > 8192) {
                response.setStatus(413);
            } else {
                next.doFilter(raw, output);
            }
        };
    }

    /** 只读查找固定样本；任何未知范围或编码都返回无记录，不读取其他店铺。 */
    private static McpSchema.CallToolResult query(Map<String, Object> arguments) {
        if (arguments == null || !arguments.keySet().equals(Set.of("sku", "tenantId", "shopId"))
                || !(arguments.get("sku") instanceof String sku) || !sku.matches(SKU_PATTERN)
                || integer(arguments.get("tenantId")) <= 0 || integer(arguments.get("shopId")) <= 0) {
            return McpSchema.CallToolResult.builder().isError(true).addTextContent("INVALID_ARGUMENTS").build();
        }
        long tenant = integer(arguments.get("tenantId"));
        long shop = integer(arguments.get("shopId"));
        var fixture = DATA.get(new FixtureKey(tenant, shop, sku));
        var result = new HashMap<String, Object>(Map.of("sku", sku, "tenantId", tenant, "shopId", shop, "source", SOURCE,
                "status", fixture == null ? "EMPTY" : "AVAILABLE"));
        if (fixture != null) {
            result.put("supplierCode", fixture.code());
            result.put("leadTimeDays", fixture.days());
            result.put("weeklyCapacity", fixture.capacity());
        }
        return McpSchema.CallToolResult.builder().isError(false).structuredContent(result).addTextContent(SOURCE).build();
    }

    private static long integer(Object value) {
        return value instanceof Integer || value instanceof Long ? ((Number) value).longValue() : -1;
    }

    /** @param tomcat 当前独立监听器
     *  @param server 管理会话的协议服务
     *  @param base 本次启动的临时 Tomcat 目录
     */
    public record Instance(Tomcat tomcat, McpSyncServer server, Path base) implements AutoCloseable {
        public int port() { return tomcat.getConnector().getLocalPort(); }

        @Override public void close() {
            try { server.close(); } catch (RuntimeException ignored) { /* 继续停止监听器 */ }
            try { tomcat.stop(); } catch (Exception ignored) { /* 部分初始化时允许停止失败 */ }
            try { tomcat.destroy(); } catch (Exception ignored) { /* 仍清理本次目录 */ }
            try (var paths = Files.walk(base)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            } catch (java.io.IOException ignored) { /* Windows 在进程退出前可能仍持有临时文件 */ }
        }
    }

    private record FixtureKey(long tenant, long shop, String sku) {}
    private record Fixture(String code, int days, int capacity) {}
}
