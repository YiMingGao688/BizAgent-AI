package com.bizagent.agent.mcp;

import io.modelcontextprotocol.spec.McpSchema;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** 固定的供应商 MCP 契约。协议侧范围字段由应用注入，模型侧仅能指定 SKU。 */
public final class SupplierContract {
    public static final String TOOL = "querySupplierLeadTime";
    public static final String SOURCE = "SIMULATED_SUPPLIER_V1";
    public static final String SKU_PATTERN = "^[A-Z0-9][A-Z0-9._-]{0,39}$";
    public static final String TOKEN_HEADER = "X-BizAgent-Mcp-Token";
    private static final List<String> FIELDS = List.of("sku", "tenantId", "shopId");
    private static final Map<String, Object> TYPES = Map.of("sku", Map.of("type", "string", "pattern", SKU_PATTERN),
            "tenantId", Map.of("type", "integer", "minimum", 1), "shopId", Map.of("type", "integer", "minimum", 1));

    private SupplierContract() {}

    /** 供两端共享的固定协议 Schema。应用侧仍独立检查每个实参和回执。 */
    public static McpSchema.JsonSchema inputSchema() {
        return new McpSchema.JsonSchema("object", TYPES, FIELDS, false, null, null);
    }

    /** 只接受约定的同名只读工具。展示描述、服务端提示和其他工具不会进入模型。 */
    public static boolean matches(McpSchema.Tool tool) {
        var schema = tool == null ? null : tool.inputSchema();
        return schema != null && TOOL.equals(tool.name()) && "object".equals(schema.type())
                && Boolean.FALSE.equals(schema.additionalProperties()) && TYPES.equals(schema.properties())
                && schema.required() != null && schema.required().size() == FIELDS.size()
                && Set.copyOf(FIELDS).equals(Set.copyOf(schema.required()))
                && schema.defs() == null && schema.definitions() == null
                && tool.annotations() != null && Boolean.TRUE.equals(tool.annotations().readOnlyHint())
                && !Boolean.TRUE.equals(tool.annotations().destructiveHint())
                && !Boolean.TRUE.equals(tool.annotations().openWorldHint());
    }
}
