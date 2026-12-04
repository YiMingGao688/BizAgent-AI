package com.bizagent.agent.harness;

import com.bizagent.agent.dto.AgentAnswer;
import com.bizagent.agent.dto.AgentAnswer.Evidence;
import com.bizagent.agent.dto.AgentUi;
import com.bizagent.agent.dto.AgentUi.PresentationFormat;
import com.bizagent.business.api.query.ReplenishmentAdvice.Decision;
import org.springframework.security.access.AccessDeniedException;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** 校验模型的布局意图，只把白名单视图绑定到已选中的本轮证据。 */
public final class AgentUiBinder {
    private static final int INPUT_VERSION = 2;
    private static final int DELIVERY_VERSION = 1;
    private static final int MAX_NODES = 12;
    private static final int MAX_CHILDREN = 4;
    private static final Map<String, View> VIEWS = Map.of(
            "summary", new View("经营分析", null, Set.of("text")),
            "salesTotals", new View("支付经营指标", AgentAnswer.Statistics.class, Set.of("kpi", "table")),
            "periodUnits", new View("两期支付销量", AgentAnswer.Statistics.class, Set.of("bar", "table"), BusinessTool.Kind.STATISTICS),
            "dailyAmount", new View("每日支付金额", AgentAnswer.Trend.class, Set.of("bar", "line", "table"), BusinessTool.Kind.TREND),
            "skuUnits", new View("两期商品销量", AgentAnswer.Contribution.class, Set.of("bar", "table"), BusinessTool.Kind.CONTRIBUTION),
            "skuMix", new View("所列 SKU 本期销量构成", AgentAnswer.Contribution.class, Set.of("pie")),
            "stock", new View("库存快照", AgentAnswer.Inventory.class, Set.of("inventory")),
            "sources", new View("企业制度引用", AgentAnswer.Knowledge.class, Set.of("citations")),
            "suggestion", new View("补货建议", null, Set.of("advice"))
    );
    private static final Map<String, Widget> WIDGETS = catalog();
    private static final Set<String> SHAPE_FIELDS = Set.of("version", "nodes", "type", "columns", "children", "widget", "dataRef", "view");
    private static final Set<String> DIAGNOSTIC_NAMES = Set.of("overview", "metrics", "statistics", "trend", "sales", "inventory");

    /** 组件、口径、标题与证据类型由同一表定义。组合名只存在于模型侧。 */
    private static Map<String, Widget> catalog() {
        Map<String, Widget> widgets = new TreeMap<>();
        VIEWS.forEach((key, view) -> view.types().forEach(type -> widgets.put(key + "." + type, new Widget(key, type, view))));
        return java.util.Collections.unmodifiableMap(widgets);
    }

    /** 原生供应商格式保持当前配置。此处只提供提示词约束，Java 仍逐节点执行白名单校验。 */
    static String instructions() {
        return """
                自主选择满足问题和展示偏好的布局，ui.version=%d。只允许下面表中的 widget 字面值。
                叶子只写 widget 字符串，同类证据确有多个时才用可选的当轮 dataRef。
                一组写 {"type":"group","columns":2,"children":[叶子]}，列数 1 或 2，最多 %d 个叶子，不嵌套。
                统计总节点含组最多 %d 个。保留组件顺序。不得自拟组合或填写标题、数字、动作、HTML、URL。
                切换展示形式只换同口径的 widget。使用本轮齐备的证据，缺少可用布局时可以省略 ui。
                形状示意 {"version":%d,"nodes":[{"widget":"%s"}]}。按实际问题自行选择组合。
                """.formatted(INPUT_VERSION, MAX_CHILDREN, MAX_NODES, INPUT_VERSION, "summary.text")
                + WIDGETS.entrySet().stream().map(entry -> entry.getKey() + " = " + entry.getValue().view().title())
                .collect(java.util.stream.Collectors.joining("\n", "", "\n"));
    }

    /** 布局形状使用与绑定器相同的版本、组合白名单和局部上限。总节点数和证据仍由绑定器核验。 */
    static Map<String, Object> modelSchema() {
        var leaf = Map.of("type", "object", "additionalProperties", false, "required", List.of("widget"),
                "properties", Map.of(
                        "widget", Map.of("type", "string", "enum", List.copyOf(WIDGETS.keySet())),
                        "dataRef", Map.of("type", "string", "minLength", 1, "maxLength", 80)));
        var group = Map.of("type", "object", "additionalProperties", false,
                "required", List.of("type", "columns", "children"), "properties", Map.of(
                        "type", Map.of("const", "group"),
                        "columns", Map.of("type", "integer", "minimum", 1, "maximum", 2),
                        "children", Map.of("type", "array", "minItems", 1, "maxItems", MAX_CHILDREN, "items", leaf)));
        return Map.of("type", "object", "additionalProperties", false, "required", List.of("version", "nodes"),
                "properties", Map.of(
                        "version", Map.of("type", "integer", "const", INPUT_VERSION),
                        "nodes", Map.of("type", "array", "minItems", 1, "maxItems", MAX_NODES,
                                "items", Map.of("oneOf", List.of(leaf, group)))));
    }

    /** 修复请求只告知可以绑定的视图。无需把业务值或知识原文再次发送给模型。 */
    static String availableWidgets(Collection<Evidence> evidence, boolean hasAdvice) {
        return WIDGETS.entrySet().stream().filter(entry -> {
            var widget = entry.getValue();
            return widget.view().source() == null
                    ? "summary".equals(widget.key()) || hasAdvice
                    : evidence.stream().anyMatch(fact -> widget.view().source().isInstance(fact.data()));
        }).map(Map.Entry::getKey).collect(java.util.stream.Collectors.joining("、"));
    }

    /** 无效布局只丢弃 UI。主答复的证据校验始终先于此步骤。 */
    Binding bind(JsonNode layout, Collection<Evidence> evidence, Decision advice) {
        if (layout == null) return new Binding(null, "MISSING_UI at ui");
        try {
            return new Binding(validLayout(layout, evidence, advice), null);
        } catch (InvalidLayout invalid) {
            return new Binding(null, invalid.getMessage());
        }
    }

    /**
     * 在已由会话存储取回并核权的答复中，仅更换唯一可转换叶子的显示类型。
     * 同一白名单决定哪些数据口径支持柱图和表格。展示请求不提供组件引用或业务字段。
     *
     * @param stored 应用先前绑定并持久化的交付布局
     * @param answer 同一原任务的服务端证据和工具记录，供引用复核
     * @param format 用户显式选择的柱图或表格
     * @return 只改变显示类型的布局，没有唯一可转换组件时为空
     * @throws AccessDeniedException 选中叶子的原始绑定无法与原任务工具记录对账
     */
    public static AgentUi project(AgentUi stored, JsonNode answer, PresentationFormat format) {
        if (stored == null || stored.version() != DELIVERY_VERSION || stored.nodes() == null) return null;
        var candidates = stored.nodes().stream()
                .flatMap(node -> "group".equals(node.type()) ? node.children().stream() : java.util.stream.Stream.of(node))
                .filter(AgentUiBinder::switchable).limit(2).toList();
        if (candidates.size() != 1) return null;
        var target = candidates.getFirst();
        var spec = VIEWS.get(target.view());
        requireSnapshotBinding(answer, target.dataRef(), spec.presentationTool());
        var changed = new AgentUi.Node(format.name().toLowerCase(Locale.ROOT), spec.title(),
                target.view(), target.dataRef(), null, null);
        return new AgentUi(DELIVERY_VERSION, stored.nodes().stream().map(node -> {
            if (node == target) return changed;
            if (!"group".equals(node.type())) return node;
            return new AgentUi.Node(node.type(), null, null, null, node.columns(),
                    node.children().stream().map(child -> child == target ? changed : child).toList());
        }).toList());
    }

    /** 只替换本来已是柱图或表格、且同口径支持两种格式的叶子。 */
    private static boolean switchable(AgentUi.Node node) {
        var spec = node.view() == null ? null : VIEWS.get(node.view());
        return spec != null && spec.presentationTool() != null && spec.types().containsAll(Set.of("bar", "table"))
                && ("bar".equals(node.type()) || "table".equals(node.type()));
    }

    /** 引用必须指向原任务登记的唯一同工具事实，参数也须与当时真实执行一致。 */
    private static void requireSnapshotBinding(JsonNode answer, String ref, BusinessTool.Kind tool) {
        if (ref == null || !ref.startsWith(answer.path("requestId").asText() + "-")) {
            throw new AccessDeniedException("Invalid snapshot evidence");
        }
        var facts = answer.path("evidence").valueStream().filter(item -> ref.equals(item.path("ref").asText())).limit(2).toList();
        var calls = answer.path("executions").valueStream().filter(item -> ref.equals(item.path("evidenceRef").asText())).limit(2).toList();
        if (facts.size() != 1 || calls.size() != 1) throw new AccessDeniedException("Invalid snapshot evidence");
        var fact = facts.getFirst();
        var call = calls.getFirst();
        if (!tool.name.equals(fact.path("tool").asText()) || !tool.name.equals(call.path("tool").asText())
                || !fact.path("data").isObject() || !fact.path("arguments").isObject()
                || !fact.path("arguments").equals(call.path("arguments"))) {
            throw new AccessDeniedException("Invalid snapshot evidence");
        }
    }

    /** 诊断只包含白名单枚举和数组位置。工具值与原始模型正文不写入日志。 */
    private AgentUi validLayout(JsonNode layout, Collection<Evidence> evidence, Decision advice) {
        if (!layout.isObject() || layout.size() != 2 || !layout.has("nodes") || !layout.has("version")) throw invalid("UI_FIELDS", "ui");
        if (!layout.path("version").isIntegralNumber() || !layout.path("version").canConvertToInt()
                || layout.path("version").asInt() != INPUT_VERSION) throw invalid("UI_VERSION", "ui.version");
        if (!layout.path("nodes").isArray() || layout.path("nodes").isEmpty() || layout.path("nodes").size() > MAX_NODES) {
            throw invalid("UI_NODES", "ui.nodes");
        }
        var nodes = new ArrayList<AgentUi.Node>();
        int count = 0;
        for (var input : layout.get("nodes")) {
            var node = bindNode(input, evidence, advice != null, "ui.nodes[" + nodes.size() + "]");
            count += node.children() == null ? 1 : 1 + node.children().size();
            if (count > MAX_NODES) throw invalid("UI_COUNT", "ui.nodes");
            nodes.add(node);
        }
        return new AgentUi(DELIVERY_VERSION, List.copyOf(nodes));
    }

    /** 分组只允许一层，根以外的每个节点均走同一叶子白名单。 */
    private AgentUi.Node bindNode(JsonNode input, Collection<Evidence> facts, boolean hasAdvice, String path) {
        if (!"group".equals(input.path("type").asText())) return bindLeaf(input, facts, hasAdvice, path);
        var children = input.path("children");
        var columns = input.path("columns");
        if (!input.isObject() || input.size() != 3 || !columns.isIntegralNumber() || !columns.canConvertToInt()
                || columns.asInt() < 1 || columns.asInt() > 2 || !children.isArray()
                || children.isEmpty() || children.size() > MAX_CHILDREN) {
            throw invalid("GROUP_FIELDS_OR_SIZE", path);
        }
        var resolved = new ArrayList<AgentUi.Node>();
        for (var child : children) {
            var leaf = bindLeaf(child, facts, hasAdvice, path + ".children[" + resolved.size() + "]");
            resolved.add(leaf);
        }
        return new AgentUi.Node("group", null, null, null, columns.asInt(), List.copyOf(resolved));
    }

    /** 视图决定可使用的数据类型。显式引用必须精确匹配，省略时只绑定本轮已选中的同类型证据。 */
    private AgentUi.Node bindLeaf(JsonNode input, Collection<Evidence> facts, boolean hasAdvice, String path) {
        boolean explicitRef = input.has("dataRef");
        if (!input.isObject() || input.size() != (explicitRef ? 2 : 1) || !input.path("widget").isString()
                || explicitRef && !input.path("dataRef").isString()) {
            throw invalid("LEAF_FIELDS", path);
        }
        String name = input.get("widget").asString();
        String ref = explicitRef ? input.get("dataRef").asString() : null;
        if (name.length() > 32) throw invalid("WIDGET_LENGTH", path + ".widget");
        if (ref != null && (ref.isEmpty() || ref.length() > 80)) throw invalid("REFERENCE_LENGTH", path + ".dataRef");
        var widget = WIDGETS.get(name);
        if (widget == null) throw invalid("WIDGET_UNKNOWN", path + ".widget");
        String type = widget.type();
        String view = widget.key();
        var spec = widget.view();
        if (spec.source() == null) {
            String expected = "summary".equals(view) ? "summary" : "advice";
            if (ref != null && !expected.equals(ref)) throw invalid("SERVICE_REFERENCE_MISMATCH_" + view, path + ".dataRef");
            if ("advice".equals(expected) && !hasAdvice) throw invalid("ADVICE_MISSING", path);
            return new AgentUi.Node(type, spec.title(), view, expected, null, null);
        }
        var matches = facts.stream().filter(fact -> spec.source().isInstance(fact.data()))
                .filter(fact -> ref == null || ref.equals(fact.ref())).limit(2).toList();
        if (matches.size() != 1) throw invalid((ref == null ? "LAYOUT_EVIDENCE_" : "LAYOUT_REFERENCE_") + view,
                ref == null ? path + ".widget" : path + ".dataRef");
        return new AgentUi.Node(type, spec.title(), view, matches.getFirst().ref(), null, null);
    }

    /** 保留布局的有限形状、已知命名和字段位置。任意字符串、引用、字段名和工具结果均不记日志。 */
    static Object diagnosticShape(JsonNode input, int level) {
        if (input == null) return "ABSENT";
        if (level > 4) return "TRUNCATED";
        if (input.isArray()) {
            var items = new ArrayList<Object>();
            for (int i = 0; i < Math.min(input.size(), level > 2 ? MAX_CHILDREN : MAX_NODES); i++) {
                items.add(diagnosticShape(input.get(i), level + 1));
            }
            return Map.of("count", input.size(), "items", items);
        }
        if (!input.isObject()) return "INVALID_TYPE";
        var shape = new LinkedHashMap<String, Object>();
        SHAPE_FIELDS.stream().sorted().filter(input::has).forEach(key -> {
            var value = input.get(key);
            Object safe = switch (key) {
                case "nodes", "children" -> diagnosticShape(value, level + 1);
                case "version", "columns" -> value.isIntegralNumber() && value.canConvertToInt()
                        && value.asInt() >= 0 && value.asInt() <= 9 ? value.asInt() : "REDACTED";
                case "dataRef" -> value.isString() ? "REDACTED" : "INVALID_TYPE";
                default -> diagnosticName(value);
            };
            shape.put(key, safe);
        });
        if (shape.size() < input.size()) shape.put("redactedFields", input.size() - shape.size());
        return shape;
    }

    private static String diagnosticName(JsonNode value) {
        if (!value.isString()) return "INVALID_TYPE";
        String name = value.asString();
        if (WIDGETS.containsKey(name) || "group".equals(name) || diagnosticAtom(name)) return name;
        // 两个已知词组成的非法组合可以定位方向错误。其余值可能是密钥、用户内容或模型复制的原文。
        String[] words = name.length() <= 32 ? name.split("\\.", -1) : new String[0];
        return words.length == 2 && diagnosticAtom(words[0]) && diagnosticAtom(words[1]) ? name : "UNKNOWN_REDACTED";
    }

    private static boolean diagnosticAtom(String name) {
        return VIEWS.containsKey(name) || DIAGNOSTIC_NAMES.contains(name)
                || WIDGETS.values().stream().anyMatch(widget -> widget.type().equals(name));
    }

    private InvalidLayout invalid(String reason, String path) { return new InvalidLayout(reason + " at " + path); }

    /** @param ui 通过白名单复核的结构
     *  @param issue 本次回退的安全诊断，不含模型值或报文
     */
    record Binding(AgentUi ui, String issue) {}

    private static final class InvalidLayout extends RuntimeException {
        InvalidLayout(String reason) { super(reason, null, false, false); }
    }

    /** @param title 固定的口径说明
     *  @param source 对应的证据类型，服务端生成的摘要和建议为空
     *  @param types 该数据口径允许使用的组件
     *  @param presentationTool 允许切换柱图和表格的已登记工具，其余视图为空
     */
    private record View(String title, Class<? extends AgentAnswer.Data> source, Set<String> types,
                        BusinessTool.Kind presentationTool) {
        private View(String title, Class<? extends AgentAnswer.Data> source, Set<String> types) {
            this(title, source, types, null);
        }
    }
    /** 单个模型枚举精确映射到现有的前端组件和证据口径。 */
    private record Widget(String key, String type, View view) {}
}
