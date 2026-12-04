package com.bizagent.agent.harness;

import com.bizagent.agent.dto.AgentAnswer.Focus;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static com.bizagent.agent.harness.BusinessTool.Kind.CONTRIBUTION;
import static com.bizagent.agent.harness.BusinessTool.Kind.INVENTORY;
import static com.bizagent.agent.harness.BusinessTool.Kind.KNOWLEDGE;
import static com.bizagent.agent.harness.BusinessTool.Kind.STATISTICS;
import static com.bizagent.agent.harness.BusinessTool.Kind.SUPPLIER;
import static com.bizagent.agent.harness.BusinessTool.Kind.TREND;
import static java.util.Map.entry;

/** 模型业务答复的隐式 V1 协议。布局、业务事实及最终交付各自经过服务端核验。 */
final class BusinessAnswerContract {
    static final String VERSION = "bizagent.answer.v1";
    static final int MAX_LENGTH = 8192;
    static final JsonMapper STRICT_JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();
    private static final Pattern PROTOCOL_WORDS = Pattern.compile("[A-Za-z]{2,}(?:[_. -][A-Za-z]{2,}){0,3}");
    private static final Set<String> FOCUS_ATOMS = focusAtoms();
    private static final Map<Focus, Rule> RULES = Map.ofEntries(
            entry(Focus.AMOUNT, rule("支付金额", STATISTICS)),
            entry(Focus.UNITS, rule("支付件数，含两期总销量对比", STATISTICS)),
            entry(Focus.INVENTORY, rule("SKU 当前可售库存", INVENTORY)),
            entry(Focus.COVERAGE, rule("SKU 库存覆盖天数", INVENTORY)),
            entry(Focus.TREND, rule("按日的经营走势", TREND)),
            entry(Focus.CONTRIBUTION, rule("商品销量变化或下降贡献", CONTRIBUTION)),
            entry(Focus.OVERVIEW, new Rule("同一周期的全店经营概览", names(STATISTICS, TREND, CONTRIBUTION), names(KNOWLEDGE))),
            entry(Focus.KNOWLEDGE, rule("查询企业制度", KNOWLEDGE)),
            entry(Focus.BUSINESS_KNOWLEDGE, rule("经营统计结合企业制度", STATISTICS, KNOWLEDGE)),
            entry(Focus.REPLENISHMENT, new Rule("依据制度诊断 SKU 并给补货建议",
                    names(STATISTICS, INVENTORY, CONTRIBUTION, KNOWLEDGE), names(TREND))),
            entry(Focus.SUPPLIER, rule("模拟供应商交期或能力", SUPPLIER)),
            entry(Focus.SUPPLY_RISK, rule("库存、制度和交期结合分析断货风险", INVENTORY, CONTRIBUTION, KNOWLEDGE, SUPPLIER)),
            entry(Focus.CLARIFY, rule("业务范围、对象或周期需要澄清")),
            entry(Focus.UNSUPPORTED, rule("不支持的写入或操作"))
    );

    private BusinessAnswerContract() {}

    /** 核验模型答复的顶层字段和业务焦点。布局可以单独失败，由布局绑定器处理。 */
    static Proposal read(String text) {
        if (text == null || text.length() > MAX_LENGTH) throw reject("RESULT_LENGTH", "$", (JsonNode) null);
        JsonNode root;
        try {
            root = STRICT_JSON.readTree(text);
        } catch (JacksonException malformed) {
            throw reject("INVALID_JSON", "$", (JsonNode) null);
        }
        if (root == null || !root.isObject()) throw reject("RESULT_FIELDS", "$", root);
        if (!root.path("focus").isString()) throw reject("RESULT_FIELDS", "$.focus", root);
        if (!root.path("evidence").isArray() || root.path("evidence").size() > BusinessTurn.TOOL_LIMIT) {
            throw reject("RESULT_FIELDS", "$.evidence", root);
        }
        if (root.size() != (root.has("ui") ? 3 : 2)) throw reject("RESULT_FIELDS", "$", root);
        try {
            return new Proposal(Focus.valueOf(root.get("focus").asString()), root.get("evidence"), root.get("ui"));
        } catch (IllegalArgumentException unknown) {
            throw reject("UNKNOWN_FOCUS", "$.focus", root);
        }
    }

    /** 根据当前可用的工具生成业务协议说明，展示用图表或表格由布局节点表达。 */
    static String instructions(Set<String> approved) {
        String catalog = supported(approved).stream().map(focus -> {
            var rule = rule(focus);
            var optional = rule.optional().stream().filter(approved::contains).sorted().toList();
            return focus.name() + " = " + rule.purpose()
                    + (rule.required().isEmpty() ? "" : "，必需工具 " + String.join("、", rule.required().stream().sorted().toList()))
                    + (optional.isEmpty() ? "" : "，可选工具 " + String.join("、", optional));
        }).collect(Collectors.joining("\n"));
        return """
                工具完成后只返回一个 JSON 对象。顶层必须包含 focus 和 evidence，回答可附带 ui，禁止额外字段和 Markdown 围栏。
                focus 必须原样写成下列一个大写枚举，表达业务问题。图表或表格属于 ui。仅切换展示时保留已核验的业务焦点和口径，重新查询本轮事实。
                evidence 是同轮 ref 数组，最多 %d 项。必需工具的结果唯一时可省略其 ref，多候选时指定实际 ref，可选证据必须显式引用。无须显式选择时写 []。
                CLARIFY 或 UNSUPPORTED 使用空 evidence 并省略 ui。不得引用工具名、旧 ref 或占位符。
                %s
                """.formatted(BusinessTurn.TOOL_LIMIT, catalog);
    }

    /** 由相同的字段、枚举和 UI 白名单生成模型候选 Schema，供离线校验及供应商适配评估。 */
    static Map<String, Object> schema(Set<String> approved) {
        return Map.of("$schema", "https://json-schema.org/draft/2020-12/schema",
                "$id", "urn:bizagent:answer:v1",
                "type", "object", "additionalProperties", false, "required", List.of("focus", "evidence"),
                "properties", Map.of(
                        "focus", Map.of("type", "string", "enum", supported(approved).stream().map(Focus::name).toList()),
                        "evidence", Map.of("type", "array", "maxItems", BusinessTurn.TOOL_LIMIT,
                                "uniqueItems", true, "items", Map.of("type", "string")),
                        "ui", AgentUiBinder.modelSchema()));
    }

    /** 证据清单和提示词目录共用同一规则，调用方仍负责查验实际授权和引用。 */
    static Rule rule(Focus focus) {
        return RULES.get(focus);
    }

    private static List<Focus> supported(Set<String> approved) {
        return Arrays.stream(Focus.values()).filter(focus -> approved.containsAll(rule(focus).required())).toList();
    }

    private static Rule rule(String purpose, BusinessTool.Kind... required) {
        return new Rule(purpose, names(required), Set.of());
    }

    private static Set<String> names(BusinessTool.Kind... tools) {
        return Arrays.stream(tools).map(tool -> tool.name).collect(Collectors.toUnmodifiableSet());
    }

    private static Rejected reject(String check, String path, JsonNode root) {
        String focus = root == null ? "MISSING" : focusShape(root.path("focus"));
        return new Rejected(check, path, focus, layoutVersion(root == null ? null : root.get("ui")));
    }

    /** 已解析的焦点可以安全关联同轮的证据拒绝。路径不含模型字段名或引用内容。 */
    static Rejected reject(String check, String path, Proposal proposal) {
        return new Rejected(check, path, proposal.focus().name(), layoutVersion(proposal.layout()));
    }

    /** 仅保留已知技术词组成的枚举形状，任意字符串及较长内容全部脱敏。 */
    private static String focusShape(JsonNode value) {
        if (!value.isString()) return value.getNodeType().name();
        String text = value.asString();
        if (text.length() > 48 || !PROTOCOL_WORDS.matcher(text).matches()) return "REDACTED";
        return Arrays.stream(text.toUpperCase(Locale.ROOT).split("[_. -]")).allMatch(FOCUS_ATOMS::contains)
                ? text : "REDACTED";
    }

    private static Set<String> focusAtoms() {
        var safe = new HashSet<>(Set.of("ANALYSIS", "BAR", "CHART", "COMPARE", "COMPARISON", "DAILY", "GRAPH",
                "KPI", "METRIC", "PAYMENT", "PERIOD", "QUANTITY", "REPORT", "SALES", "SUMMARY", "TABLE", "TOTAL", "VOLUME"));
        for (Focus focus : Focus.values()) safe.addAll(Arrays.asList(focus.name().split("_")));
        return Set.copyOf(safe);
    }

    private static String layoutVersion(JsonNode layout) {
        if (layout == null || layout.isObject() && !layout.has("version")) return "MISSING";
        var value = layout.path("version");
        return value.isIntegralNumber() && value.canConvertToInt() && value.asInt() >= 0 && value.asInt() <= 99
                ? Integer.toString(value.asInt()) : "INVALID";
    }

    /** @param focus 严格解析后的业务焦点
     *  @param references 尚未绑定的同轮证据引用数组
     *  @param layout 可单独校验的布局提议
     */
    record Proposal(Focus focus, JsonNode references, JsonNode layout) {}
    /** @param purpose 对模型公开的业务分类说明
     *  @param required 答复必须具备的证据工具
     *  @param optional 仅按有效同轮引用选择的额外证据工具
     */
    record Rule(String purpose, Set<String> required, Set<String> optional) {}

    /** 仅保存固定路径和脱敏预览，异常中没有模型报文。 */
    static final class Rejected extends RuntimeException {
        private final String path;
        private final String focus;
        private final String layoutVersion;

        private Rejected(String check, String path, String focus, String layoutVersion) {
            super(check, null, false, false);
            this.path = path;
            this.focus = focus;
            this.layoutVersion = layoutVersion;
        }

        String path() { return path; }
        String focus() { return focus; }
        String layoutVersion() { return layoutVersion; }
    }
}
