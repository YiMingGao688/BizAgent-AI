package com.bizagent.poc.agentscope;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.core.util.JsonUtils;
import reactor.core.publisher.Mono;

import com.bizagent.poc.agentscope.ProbeProtocol.Fact;
import com.bizagent.poc.agentscope.ProbeProtocol.SaleState;
import com.bizagent.poc.agentscope.ProbeProtocol.Status;

/** 两个确定性只读工具的 SDK 适配，参数和权限由应用再次核验。 */
final class ReadOnlyProbeTool implements AgentTool {

    static final LocalDate FIXTURE_DATE = LocalDate.of(2026, 11, 20);

    private static final Set<String> INVENTORY_FIELDS = Set.of("shopId", "sku");
    private static final Set<String> SALES_FIELDS = Set.of("shopId", "date", "status", "minimumGross");

    private static final JsonMapper SDK_JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();

    private final String name;
    private final ProbeRun run;

    ReadOnlyProbeTool(String name, ProbeRun run) {
        if (!FixtureDirectory.ALL_TOOLS.contains(name)) {
            throw new IllegalArgumentException("Unknown POC tool");
        }
        this.name = name;
        this.run = run;
    }

    @Override
    public String getName() { return name; }

    @Override
    public String getDescription() {
        return inventory() ? "Read available stock for a fixture SKU in the authorized shop"
                : "Read paid sales for an ISO date and decimal threshold in the authorized shop";
    }

    @Override
    public Map<String, Object> getParameters() {
        Map<String, Object> properties = inventory()
                ? Map.of("shopId", Map.of("type", "string"), "sku", Map.of("type", "string"))
                : Map.of("shopId", Map.of("type", "string"),
                         "date", Map.of("type", "string", "format", "date"),
                         "status", Map.of("type", "string", "enum", List.of("PAID")),
                         "minimumGross", Map.of("type", "number", "minimum", 0));
        return Map.of("type", "object", "properties", properties,
                "required", properties.keySet().stream().sorted().toList(), "additionalProperties", false);
    }

    @Override
    public Boolean getStrict() { return true; }

    @Override
    public boolean isReadOnly() { return true; }

    /**
     * 复核框架上下文和当前授权，再用 Jackson 2 读取原参数并校验只读边界。
     *
     * @param param SDK 调度参数及本次真实运行上下文
     * @return 已核验工具事实或安全的错误结果
     */
    @Override
    public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
        return Mono.fromSupplier(() -> {
            try {
                run.verifyToolContext(name, param.getRuntimeContext());
                Fact data = run.record(query(readArguments(param)));
                return ToolResultBlock.text(JsonUtils.getJsonCodec().toJson(toolWire(data)));
            } catch (ProbeRun.Rejected problem) {
                return ToolResultBlock.error(problem.code);
            } catch (Exception problem) {
                return ToolResultBlock.error(run.reject(Status.FAILED, "INVALID_TOOL_ARGUMENTS").code);
            }
        });
    }

    /** SDK 的原始 JSON 保留数值精度，缺字段、额外字段和重复键均拒绝。 */
    private Map<String, Object> readArguments(ToolCallParam param) throws Exception {
        if (param.getToolUseBlock() == null || param.getToolUseBlock().hasMalformedArguments()) {
            throw run.reject(Status.FAILED, "INVALID_TOOL_ARGUMENTS");
        }
        String raw = JsonUtils.resolveToolCallArgsJson(param.getToolUseBlock());
        if (raw.length() > 4096) {
            throw run.reject(Status.FAILED, "INVALID_TOOL_ARGUMENTS");
        }
        Map<String, Object> input = SDK_JSON.readValue(raw, new TypeReference<>() {});
        if (input == null || !(inventory() ? INVENTORY_FIELDS : SALES_FIELDS).equals(input.keySet())) {
            throw run.reject(Status.FAILED, "INVALID_TOOL_ARGUMENTS");
        }
        return input;
    }

    /** 服务端身份限定店铺，SKU、日期、支付口径与金额均为固定的模拟查询条件。 */
    private Fact query(Map<String, Object> input) {
        if (!(input.get("shopId") instanceof String shopId) || !run.actor().shopId().equals(shopId)) {
            throw run.reject(Status.DENIED, "SHOP_SCOPE");
        }
        boolean firstTenant = run.actor().tenantId().equals("tenant-a");
        if (inventory()) {
            if (!"SKU-01".equals(input.get("sku"))) {
                throw run.reject(Status.FAILED, "INVALID_TOOL_ARGUMENTS");
            }
            return new Fact(null, name, shopId, "SKU-01", FIXTURE_DATE, firstTenant ? 17 : 61, null, null);
        }

        LocalDate date = LocalDate.parse((String) input.get("date"));
        SaleState saleState = SaleState.valueOf((String) input.get("status"));
        if (!FIXTURE_DATE.equals(date) || !(input.get("minimumGross") instanceof Number number)) {
            throw run.reject(Status.FAILED, "INVALID_TOOL_ARGUMENTS");
        }
        BigDecimal minimum = new BigDecimal(number.toString());
        if (minimum.signum() < 0 || minimum.scale() > 2 || minimum.compareTo(new BigDecimal("100000")) > 0) {
            throw run.reject(Status.FAILED, "INVALID_TOOL_ARGUMENTS");
        }
        BigDecimal gross = new BigDecimal(firstTenant ? "1288.30" : "9850.23");
        return new Fact(null, name, shopId, null, date, null,
                gross.compareTo(minimum) >= 0 ? gross : new BigDecimal("0.00"), saleState);
    }

    /** 工具消息用框架编解码器序列化，跨边界采用明确的日期和枚举文本。 */
    private Map<String, Object> toolWire(Fact data) {
        Map<String, Object> wire = new LinkedHashMap<>();
        wire.put("ref", data.ref());
        wire.put("tool", data.tool());
        wire.put("shopId", data.shopId());
        wire.put("date", data.date().toString());
        if (inventory()) {
            wire.put("sku", data.sku());
            wire.put("availableStock", data.availableStock());
        } else {
            wire.put("grossPaid", data.grossPaid());
            wire.put("saleState", data.saleState().name());
        }
        return wire;
    }

    private boolean inventory() {
        return FixtureDirectory.INVENTORY.equals(name);
    }
}
