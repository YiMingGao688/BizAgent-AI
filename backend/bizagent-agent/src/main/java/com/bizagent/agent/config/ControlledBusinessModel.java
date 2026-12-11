package com.bizagent.agent.config;

import com.bizagent.agent.mcp.SupplierContract;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.SystemMessage;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.message.UserMessage;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.util.JsonUtils;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** 本机固定场景模型。在真实 Harness 中走工具循环，所有事实由业务服务提供。 */
final class ControlledBusinessModel implements Model {
    private static final Pattern SKU = Pattern.compile("(?i)(?<![A-Z0-9-])SKU-[A-Z0-9-]+");
    private static final Pattern DAYS = Pattern.compile("(?:最近|近|过去)\\s*([0-9]{1,2})\\s*天");
    private static final Pattern WRITE = Pattern.compile("下单|审批|修改|删除|创建|写入|扣减|(?:实际|直接|执行|替我|给我)补货|生成补货草案|办理退款");
    private static final Pattern KNOWLEDGE_INTENT = Pattern.compile("制度|政策|规程|规则|条款|文档|知识库|补货建议|需要补货|建议补货|建议补多少|该补多少|预警线|预警阈值");
    private static final Pattern ADVICE_INTENT = Pattern.compile("补货建议|需要补货|建议补货|建议补多少|该补多少|补货量|补货多少|怎么补货");
    private static final Pattern OTHER_SCOPE = Pattern.compile("跨租户|跨店铺|其他店|另一家|所有店|全店汇总|别的店|其它店|(?:租户|店铺)\\s*[0-9]");
    private static final Pattern NAMED_SHOP = Pattern.compile("旗舰店|奥莱店|体验店|专营店|直营店");
    private static final Pattern SCOPE_LABELS = Pattern.compile("本次范围：租户「([^」]*)」，店铺「([^」]*)」。");
    private static final Pattern PRIOR_SKU = Pattern.compile("本会话最近核验的单一 SKU「([A-Z0-9][A-Z0-9._-]{0,39})」。");
    private static final Pattern PRIOR_DAYS = Pattern.compile("本会话最近核验的统计窗口「([0-9]{1,2})」");
    private static final Pattern PRIOR_FOCUS = Pattern.compile("本会话最近核验的查询焦点「([A-Z_]+)」");
    private static final Pattern REFORMAT = Pattern.compile("^(?:请)?(?:(?:把)?(?:上面|刚才|上一条)(?:的)?(?:结果|数据)?[，、 ]*)?(?:换成|改成|改用|换用)(?:一个?)?(?:表格|柱状图|折线图|饼图)");
    private static final Pattern REFERENCE = Pattern.compile("它|这个商品|该商品|这个 SKU|这个SKU|这个款|这款");

    @Override
    public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> schemas, GenerateOptions options) {
        // 近期历史同样含用户消息，固定场景只处理最后一条用户提问。
        String question = messages.reversed().stream().filter(UserMessage.class::isInstance)
                .map(Msg::getTextContent).findFirst().orElse("");
        String context = messages.stream().filter(SystemMessage.class::isInstance).map(Msg::getTextContent)
                .filter(text -> text.contains("本次范围：")).findFirst().orElse("");
        var available = schemas.stream().map(ToolSchema::getName).collect(Collectors.toUnmodifiableSet());
        var plan = plan(question, context, available);
        var facts = new LinkedHashMap<String, String>();
        messages.stream().flatMap(msg -> msg.getContentBlocks(ToolResultBlock.class).stream())
                .flatMap(result -> result.getOutput().stream())
                .filter(TextBlock.class::isInstance).map(TextBlock.class::cast)
                .map(TextBlock::getText).filter(text -> text.startsWith("{"))
                .map(text -> JsonUtils.getJsonCodec().fromJson(text, Map.class))
                .forEach(fact -> {
                    if (fact.get("tool") instanceof String tool && fact.get("ref") instanceof String ref) {
                        facts.put(tool, ref);
                    }
                });
        if (plan.calls().isEmpty() || !facts.isEmpty()) {
            var reply = new LinkedHashMap<String, Object>();
            reply.put("focus", plan.focus());
            reply.put("evidence", List.copyOf(facts.values()));
            if (!facts.isEmpty()) reply.put("ui", fixtureLayout(plan.focus(), format(question), facts.keySet()));
            return Flux.just(ChatResponse.builder().content(List.of(TextBlock.builder()
                            .text(JsonUtils.getJsonCodec().toJson(reply)).build()))
                    .finishReason("stop").build());
        }
        var calls = plan.calls().stream().map(tool -> ToolUseBlock.builder().id("call_" + UUID.randomUUID())
                .name(tool.name()).input(tool.arguments()).content(JsonUtils.getJsonCodec().toJson(tool.arguments()))
                .build()).toList();
        return Flux.just(ChatResponse.builder().content(List.copyOf(calls)).finishReason("tool_calls").build());
    }

    @Override
    public String getModelName() {
        return "bizagent-controlled";
    }

    /** 按演示场景组合对象与查询范围。交集场景使用组合查询，权限或对象不明确时请求澄清。 */
    private Plan plan(String question, String context, Set<String> available) {
        if (WRITE.matcher(question).find()) {
            return new Plan("UNSUPPORTED", List.of(), Map.of());
        }
        var labels = SCOPE_LABELS.matcher(context);
        String scopeText = labels.find() ? question.replace(labels.group(1), "").replace(labels.group(2), "") : question;
        if (OTHER_SCOPE.matcher(question).find() || NAMED_SHOP.matcher(scopeText).find()) {
            return new Plan("CLARIFY", List.of(), Map.of());
        }
        if (REFORMAT.matcher(question.strip()).find()) return replay(context);
        var inputSku = SKU.matcher(question);
        var priorSku = PRIOR_SKU.matcher(context);
        boolean referencesSku = REFERENCE.matcher(question).find();
        boolean explicitSku = inputSku.find();
        String sku = explicitSku ? inputSku.group().toUpperCase(Locale.ROOT)
                : referencesSku && priorSku.find() ? priorSku.group(1) : null;
        if (explicitSku && inputSku.find()) {
            return new Plan("CLARIFY", List.of(), Map.of());
        }
        boolean coverage = question.contains("支撑") || question.contains("覆盖") || question.contains("卖几天")
                || question.contains("卖多久") || question.contains("撑几天");
        boolean inventoryQuestion = question.contains("库存") || question.contains("可售") || coverage;
        boolean policyQuestion = KNOWLEDGE_INTENT.matcher(question).find();
        boolean overview = question.contains("分析") || question.contains("经营") || question.contains("概况");
        boolean trend = question.contains("趋势") || question.contains("每天") || question.contains("逐日");
        var numeric = DAYS.matcher(question);
        var priorDays = PRIOR_DAYS.matcher(context);
        boolean contribution = question.contains("下降") || question.contains("贡献") || question.contains("下滑")
                || question.contains("商品销量") && (question.contains("对比") || question.contains("比较"));
        boolean unclearPeriod = question.contains("上月") || question.contains("本月") || question.contains("昨天") || question.contains("今天");
        int days = numeric.find() ? Integer.parseInt(numeric.group(1)) : question.contains("七天") ? 7
                : referencesSku && !unclearPeriod && priorDays.find() ? Integer.parseInt(priorDays.group(1))
                : contribution && !unclearPeriod ? 7 : 0;
        // 可控模型为联调挑选真实工具；供应商、库存、销量和制度值仍由各自来源返回。
        if (question.contains("供应商") || question.contains("交付周期") || question.contains("供货能力")) {
            if (sku == null || !available.contains(SupplierContract.TOOL)) return new Plan("CLARIFY", List.of(), Map.of());
            var supplier = new Call(SupplierContract.TOOL, Map.of("sku", sku));
            if (inventoryQuestion || policyQuestion || question.contains("断货")) {
                if (!available.containsAll(Set.of("queryInventory", "querySkuContribution", "searchKnowledge"))) {
                    return new Plan("CLARIFY", List.of(), Map.of());
                }
                return supplyRisk(sku, supplier);
            }
            return new Plan("SUPPLIER", List.of(supplier));
        }
        // 可控模式用已有的制度和库存条件组合演示场景，资格、数量和引用仍来自工具。
        boolean advisory = ADVICE_INTENT.matcher(question).find() || policyQuestion && inventoryQuestion && sku != null;
        if (advisory || policyQuestion) {
            var search = new Call("searchKnowledge", Map.of("query", advisory
                    ? "库存管理 补货制度 规则编号 预警覆盖天数 目标覆盖天数" : question, "topK", 5));
            // 经营窗口已明确时先交付店铺概览，SKU 的选择只约束补货计算。
            if (advisory && overview && days >= 1 && days <= 30 && (sku == null || days != 7)) {
                if (!available.containsAll(Set.of("querySalesStatistics", "querySalesTrend", "querySkuContribution"))) {
                    return new Plan("CLARIFY", List.of(), Map.of());
                }
                return overview(days, available.contains("searchKnowledge") ? List.of(search) : List.of());
            }
            if (!available.contains("searchKnowledge") || advisory && (sku == null || !available.contains("queryInventory"))) {
                return new Plan("CLARIFY", List.of(), Map.of());
            }
            if (advisory) {
                var calls = new ArrayList<>(List.of(new Call("queryInventory", Map.of("sku", sku)),
                        new Call("querySalesStatistics", Map.of("days", 7)),
                        new Call("querySkuContribution", Map.of("days", 7, "sku", sku)), search));
                if (overview || trend) calls.add(new Call("querySalesTrend", Map.of("days", 7)));
                return new Plan("REPLENISHMENT", calls);
            }
            if (question.contains("经营") || question.contains("销售")) {
                return new Plan("BUSINESS_KNOWLEDGE", List.of(new Call("querySalesStatistics", Map.of("days", 7)), search));
            }
            return new Plan("KNOWLEDGE", List.of(search));
        }
        if (question.contains("补货") || question.contains("退款")) return new Plan("UNSUPPORTED", List.of(), Map.of());
        if (inventoryQuestion) {
            if (sku == null) {
                return new Plan("CLARIFY", List.of(), Map.of());
            }
            return new Plan(coverage ? "COVERAGE" : "INVENTORY", List.of("queryInventory"), Map.of("sku", sku));
        }
        if (days < 1 || days > 30) {
            return new Plan("CLARIFY", List.of(), Map.of());
        }
        var arguments = Map.<String, Object>of("days", days);
        if (contribution) {
            if (referencesSku && sku == null) {
                return new Plan("CLARIFY", List.of(), Map.of());
            }
            return new Plan("CONTRIBUTION", List.of("querySkuContribution"),
                    sku == null ? arguments : Map.of("days", days, "sku", sku));
        }
        if (trend) {
            return new Plan("TREND", List.of("querySalesTrend"), arguments);
        }
        if (overview) {
            return overview(days, List.of());
        }
        if (question.contains("销售额") || question.contains("金额")) {
            return new Plan("AMOUNT", List.of("querySalesStatistics"), arguments);
        }
        if (question.contains("销量") || question.contains("多少件") || question.contains("卖了") || question.contains("卖出")) {
            return new Plan("UNITS", List.of("querySalesStatistics"), arguments);
        }
        return new Plan("CLARIFY", List.of(), Map.of());
    }

    /** 使用同一天数查询店铺合计、每日趋势及全店 SKU 下降贡献。 */
    private Plan overview(int days, List<Call> related) {
        var arguments = Map.<String, Object>of("days", days);
        var calls = new ArrayList<>(List.of(new Call("querySalesStatistics", arguments),
                new Call("querySalesTrend", arguments), new Call("querySkuContribution", arguments)));
        calls.addAll(related);
        return new Plan("OVERVIEW", calls);
    }

    /** 测试追问只复用核验过的意图和参数，同一组数字必须重新走工具调用。 */
    private Plan replay(String context) {
        var previous = PRIOR_FOCUS.matcher(context);
        if (!previous.find()) return new Plan("CLARIFY", List.of(), Map.of());
        String focus = previous.group(1);
        var sku = PRIOR_SKU.matcher(context);
        if (("INVENTORY".equals(focus) || "COVERAGE".equals(focus)) && sku.find()) {
            return new Plan(focus, List.of("queryInventory"), Map.of("sku", sku.group(1)));
        }
        var window = PRIOR_DAYS.matcher(context);
        if (!window.find()) return new Plan("CLARIFY", List.of(), Map.of());
        int days = Integer.parseInt(window.group(1));
        var arguments = Map.<String, Object>of("days", days);
        return switch (focus) {
            case "UNITS", "AMOUNT" -> new Plan(focus, List.of("querySalesStatistics"), arguments);
            case "TREND" -> new Plan(focus, List.of("querySalesTrend"), arguments);
            case "CONTRIBUTION" -> new Plan(focus, List.of("querySkuContribution"),
                    sku.find() ? Map.of("days", days, "sku", sku.group(1)) : arguments);
            case "OVERVIEW" -> overview(days, List.of());
            default -> new Plan("CLARIFY", List.of(), Map.of());
        };
    }

    /** 可重放的联合查询只提供参数，所有展示及风险条件通过本轮证据校验。 */
    private Plan supplyRisk(String sku, Call supplier) {
        return new Plan("SUPPLY_RISK", List.of(new Call("queryInventory", Map.of("sku", sku)),
                new Call("querySkuContribution", Map.of("days", 7, "sku", sku)),
                new Call("searchKnowledge", Map.of("query", "库存管理 补货制度 规则编号 预警覆盖天数 目标覆盖天数", "topK", 5)), supplier));
    }

    /** 可控模型仅用于自动化与本地验证，按显式展示偏好构造可重放的布局样例。 */
    private Map<String, Object> fixtureLayout(String focus, String format, Set<String> sources) {
        var nodes = new ArrayList<Map<String, ?>>();
        nodes.add(leaf("text", "summary"));
        boolean table = "table".equals(format);
        if (sources.contains("querySalesStatistics")) {
            boolean units = "UNITS".equals(focus);
            nodes.add(leaf(table ? "table" : units ? "bar" : "kpi", units ? "periodUnits" : "salesTotals"));
        }
        if (sources.contains("querySalesTrend")) {
            nodes.add(leaf(table ? "table" : "bar".equals(format) ? "bar" : "line", "dailyAmount"));
        }
        if (sources.contains("querySkuContribution")) {
            nodes.add("pie".equals(format) ? leaf("pie", "skuMix")
                    : leaf("bar".equals(format) || "auto".equals(format) && "CONTRIBUTION".equals(focus) ? "bar" : "table",
                            "skuUnits"));
        }
        if (sources.contains("queryInventory")) {
            nodes.add("REPLENISHMENT".equals(focus)
                    ? Map.of("type", "group", "columns", 2, "children", List.of(
                            leaf("inventory", "stock"), leaf("advice", "suggestion")))
                    : leaf("inventory", "stock"));
        }
        if (sources.contains("searchKnowledge")) nodes.add(leaf("citations", "sources"));
        return Map.of("version", 2, "nodes", nodes);
    }

    private String format(String question) {
        if (question.contains("表格")) return "table";
        if (question.contains("柱状图")) return "bar";
        if (question.contains("折线图")) return "line";
        if (question.contains("饼图")) return "pie";
        return "auto";
    }

    private Map<String, String> leaf(String type, String view) {
        return Map.of("widget", view + "." + type);
    }

    /** @param focus 交付摘要所用的固定意图
     *  @param calls 每个授权工具及其独立参数
     */
    private record Plan(String focus, List<Call> calls) {
        Plan(String focus, List<String> tools, Map<String, Object> arguments) {
            this(focus, tools.stream().map(tool -> new Call(tool, arguments)).toList());
        }
    }
    /** @param name 实际工具名称
     *  @param arguments 只读工具的业务参数
     */
    private record Call(String name, Map<String, Object> arguments) {}
}
