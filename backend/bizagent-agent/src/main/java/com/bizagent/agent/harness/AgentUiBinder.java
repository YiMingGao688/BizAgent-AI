package com.bizagent.agent.harness;

import com.bizagent.agent.dto.AgentAnswer;
import com.bizagent.agent.dto.AgentAnswer.Evidence;
import com.bizagent.agent.dto.AgentUi;
import com.bizagent.business.api.query.ReplenishmentAdvice.Decision;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 校验模型的布局意图，只把白名单视图绑定到已选中的本轮证据。 */
final class AgentUiBinder {
    private static final int VERSION = 1;
    private static final int MAX_NODES = 12;
    private static final int MAX_CHILDREN = 4;
    private static final Map<String, View> VIEWS = Map.of(
            "summary", new View("经营分析", null, Set.of("text")),
            "salesTotals", new View("支付经营指标", AgentAnswer.Statistics.class, Set.of("kpi", "table")),
            "periodUnits", new View("两期支付销量", AgentAnswer.Statistics.class, Set.of("bar", "table")),
            "dailyAmount", new View("每日支付金额", AgentAnswer.Trend.class, Set.of("bar", "line", "table")),
            "skuUnits", new View("两期商品销量", AgentAnswer.Contribution.class, Set.of("bar", "table")),
            "skuMix", new View("所列 SKU 本期销量构成", AgentAnswer.Contribution.class, Set.of("pie")),
            "stock", new View("库存快照", AgentAnswer.Inventory.class, Set.of("inventory")),
            "sources", new View("企业制度引用", AgentAnswer.Knowledge.class, Set.of("citations")),
            "suggestion", new View("补货建议", null, Set.of("advice"))
    );

    /** 无效布局只丢弃 UI。主答复的证据校验始终先于此步骤。 */
    Binding bind(JsonNode layout, Collection<Evidence> evidence, Decision advice) {
        if (layout == null) return new Binding(null, "MISSING_UI");
        try {
            return new Binding(validLayout(layout, evidence, advice), null);
        } catch (InvalidLayout invalid) {
            return new Binding(null, invalid.getMessage());
        }
    }

    /** 诊断只包含白名单枚举和数组位置。工具值与原始模型正文不写入日志。 */
    private AgentUi validLayout(JsonNode layout, Collection<Evidence> evidence, Decision advice) {
        if (!layout.isObject() || layout.size() != 2 || !layout.has("nodes") || !layout.has("version")) throw invalid("UI_FIELDS", "ui");
        if (!layout.path("version").isIntegralNumber() || !layout.path("version").canConvertToInt()
                || layout.path("version").asInt() != VERSION) throw invalid("UI_VERSION", "ui.version");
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
        return new AgentUi(VERSION, List.copyOf(nodes));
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
        if (!input.isObject() || input.size() != (explicitRef ? 3 : 2) || !input.path("type").isString()
                || !input.path("view").isString() || explicitRef && !input.path("dataRef").isString()) {
            throw invalid("LEAF_FIELDS", path);
        }
        String type = input.get("type").asString();
        String view = input.get("view").asString();
        String ref = explicitRef ? input.get("dataRef").asString() : null;
        if (type.length() > 12 || view.length() > 16 || ref != null && ref.length() > 80) throw invalid("LEAF_LENGTH", path);
        var spec = VIEWS.get(view);
        if (spec == null) throw invalid("VIEW_UNKNOWN", path);
        if (!spec.types().contains(type)) throw invalid("COMPONENT_VIEW_MISMATCH_" + view, path);
        if (spec.source() == null) {
            String expected = "summary".equals(view) ? "summary" : "advice";
            if (ref != null && !expected.equals(ref)) throw invalid("SERVICE_REFERENCE_MISMATCH_" + view, path);
            if ("advice".equals(expected) && !hasAdvice) throw invalid("ADVICE_MISSING", path);
            return new AgentUi.Node(type, spec.title(), view, expected, null, null);
        }
        var matches = facts.stream().filter(fact -> spec.source().isInstance(fact.data()))
                .filter(fact -> ref == null || ref.equals(fact.ref())).limit(2).toList();
        if (matches.size() != 1) throw invalid((ref == null ? "LAYOUT_EVIDENCE_" : "LAYOUT_REFERENCE_") + view, path);
        return new AgentUi.Node(type, spec.title(), view, matches.getFirst().ref(), null, null);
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
     */
    private record View(String title, Class<? extends AgentAnswer.Data> source, Set<String> types) {}
}
