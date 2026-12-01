package com.bizagent.agent.harness;

import com.bizagent.agent.dto.AgentAnswer;
import com.bizagent.agent.dto.AgentAnswer.Contribution;
import com.bizagent.agent.dto.AgentAnswer.Evidence;
import com.bizagent.agent.dto.AgentAnswer.Focus;
import com.bizagent.agent.dto.AgentAnswer.Inventory;
import com.bizagent.agent.dto.AgentAnswer.Knowledge;
import com.bizagent.agent.dto.AgentAnswer.ModelState;
import com.bizagent.agent.dto.AgentAnswer.Statistics;
import com.bizagent.agent.dto.AgentAnswer.Status;
import com.bizagent.agent.dto.AgentAnswer.Supplier;
import com.bizagent.agent.dto.AgentAnswer.SupplierQuote;
import com.bizagent.agent.dto.AgentAnswer.SupplierStatus;
import com.bizagent.business.api.query.BusinessQueries;
import com.bizagent.business.api.query.BusinessQueries.SalesSummary;
import com.bizagent.business.api.query.ReplenishmentAdvice;
import com.bizagent.iam.api.IamSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Set;

import static com.bizagent.agent.harness.BusinessTool.Kind.*;
import static com.bizagent.business.api.query.BusinessQueries.SIMULATED_ANALYSIS_DATE;

/** 模型选择焦点、证据和布局。可交付的摘要、数据及引用由应用从本轮事实构造。 */
final class AgentResultDecoder {
    private static final Logger LOG = LoggerFactory.getLogger(AgentResultDecoder.class);
    private static final JsonMapper STRICT = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    private final AgentUiBinder uiBinder = new AgentUiBinder();
    private final BusinessQueries business;

    AgentResultDecoder(BusinessQueries business) {
        this.business = business;
    }

    AgentAnswer decode(BusinessTurn turn, String text, ModelState model) {
        if (text == null || text.length() > 8192) {
            throw invalid(turn, "RESULT_LENGTH");
        }
        JsonNode tree;
        try {
            tree = STRICT.readTree(text);
        } catch (JacksonException malformed) {
            throw invalid(turn, "INVALID_JSON");
        }
        if (tree == null || !tree.isObject() || tree.size() != (tree.has("ui") ? 3 : 2) || !tree.path("focus").isString()
                || !tree.path("evidence").isArray() || tree.path("evidence").size() > BusinessTurn.TOOL_LIMIT) {
            throw invalid(turn, "RESULT_FIELDS");
        }
        Focus focus;
        try {
            focus = Focus.valueOf(tree.get("focus").asString());
        } catch (IllegalArgumentException unknownFocus) {
            throw invalid(turn, "UNKNOWN_FOCUS");
        }
        Set<String> required = switch (focus) {
            case AMOUNT, UNITS -> Set.of(STATISTICS.name);
            case INVENTORY, COVERAGE -> Set.of(INVENTORY.name);
            case TREND -> Set.of(TREND.name);
            case CONTRIBUTION -> Set.of(CONTRIBUTION.name);
            case OVERVIEW -> Set.of(STATISTICS.name, TREND.name, CONTRIBUTION.name);
            case KNOWLEDGE -> Set.of(BusinessTool.Kind.KNOWLEDGE.name);
            case BUSINESS_KNOWLEDGE -> Set.of(STATISTICS.name, BusinessTool.Kind.KNOWLEDGE.name);
            case REPLENISHMENT -> Set.of(STATISTICS.name, INVENTORY.name, CONTRIBUTION.name, BusinessTool.Kind.KNOWLEDGE.name);
            case SUPPLIER -> Set.of(SUPPLIER.name);
            case SUPPLY_RISK -> Set.of(INVENTORY.name, CONTRIBUTION.name, KNOWLEDGE.name, SUPPLIER.name);
            case CLARIFY, UNSUPPORTED -> Set.of();
        };
        Set<String> optional = switch (focus) {
            case OVERVIEW -> Set.of(KNOWLEDGE.name);
            case REPLENISHMENT -> Set.of(TREND.name);
            default -> Set.of();
        };
        var selected = bindEvidence(turn, tree.get("evidence"), required, optional);
        if (focus == Focus.OVERVIEW || focus == Focus.REPLENISHMENT) requireConsistentPeriod(turn, focus, selected);
        Status status = switch (focus) {
            case CLARIFY -> Status.CLARIFY;
            case UNSUPPORTED -> Status.UNSUPPORTED;
            default -> Status.ANSWER;
        };
        var advice = focus == Focus.REPLENISHMENT ? advice(turn, selected) : null;
        var summary = switch (focus) {
            case CLARIFY -> "请确认要查询的周期或 SKU，并在顶部选择需要查看的单个店铺。";
            case UNSUPPORTED -> "经营助手提供只读经营分析，可结合当前店铺有权访问的销量、库存和企业制度给出补货建议。";
            case AMOUNT, UNITS -> sales(focus, ((Statistics) selected.get(STATISTICS.name).data()).statistics());
            case OVERVIEW -> overview(selected);
            case INVENTORY, COVERAGE -> inventory(focus, (Inventory) selected.get(INVENTORY.name).data());
            case CONTRIBUTION -> {
                var fact = selected.get(CONTRIBUTION.name);
                yield contribution((Contribution) fact.data(), (String) fact.arguments().get("sku"));
            }
            case TREND -> "已按完整自然日列出本期和对照期的支付金额，缺失日保留为数据缺失。";
            case KNOWLEDGE -> knowledgeSummary(selected);
            case BUSINESS_KNOWLEDGE -> sales(Focus.OVERVIEW, ((Statistics) selected.get(STATISTICS.name).data()).statistics())
                    + knowledgeSummary(selected);
            case REPLENISHMENT -> inventory(Focus.COVERAGE, (Inventory) selected.get(INVENTORY.name).data())
                    + knowledgeSummary(selected) + advice.message();
            case SUPPLIER -> supplierSummary(((Supplier) selected.get(SUPPLIER.name).data()).supplier());
            case SUPPLY_RISK -> supplyRisk(turn, selected);
        };
        var plan = tree.get("ui");
        var uiStarted = java.time.Instant.now();
        var layout = status == Status.ANSWER ? uiBinder.bind(plan, selected.values(), advice) : null;
        if (layout != null) {
            turn.stage("GENERATIVE_UI", "BIND", uiStarted, layout.issue() == null ? "OK" : "DEGRADED",
                    layout.issue() == null ? null : "UI_SCHEMA_REJECTED");
        }
        if (layout != null && layout.issue() != null) {
            LOG.info("经营答复布局回退 requestId={} reason={}", turn.requestId(), layout.issue());
        }
        return new AgentAnswer(turn.requestId(), status, summary, model, turn.scope(), "SIMULATED_DB",
                SIMULATED_ANALYSIS_DATE, List.copyOf(selected.values()), turn.executions(), advice, focus,
                layout == null ? null : layout.ui());
    }

    /** 核心证据缺省只绑定唯一结果，附加证据须显式引用同轮允许的工具结果。 */
    private Map<String, Evidence> bindEvidence(BusinessTurn turn, JsonNode references, Set<String> required,
                                               Set<String> optional) {
        var observed = turn.evidence();
        var selected = new LinkedHashMap<String, Evidence>();
        for (var value : references) {
            var fact = value.isString() ? observed.get(value.asString()) : null;
            if (fact == null || !required.contains(fact.tool()) && !optional.contains(fact.tool())
                    || selected.putIfAbsent(fact.tool(), fact) != null) {
                throw invalid(turn, "EVIDENCE_REFERENCE");
            }
        }
        for (String tool : required.stream().sorted().toList()) {
            if (selected.containsKey(tool)) continue;
            var candidates = observed.values().stream().filter(fact -> tool.equals(fact.tool())).limit(2).toList();
            if (candidates.size() != 1) {
                LOG.debug("经营答复证据选择 requestId={} tool={} candidates={}", turn.requestId(), tool, candidates.size());
                throw invalid(turn, "EVIDENCE_MISSING_OR_AMBIGUOUS");
            }
            selected.put(tool, candidates.getFirst());
        }
        return selected;
    }

    /** 店铺概览要求全店贡献榜。组合视图中统计、逐日趋势和贡献使用同一分析窗口。 */
    private void requireConsistentPeriod(BusinessTurn turn, Focus focus, Map<String, Evidence> selected) {
        var window = selected.get(STATISTICS.name).arguments().get("days");
        var contributions = selected.get(CONTRIBUTION.name).arguments();
        var trend = selected.get(TREND.name);
        if (!window.equals(contributions.get("days"))
                || trend != null && !window.equals(trend.arguments().get("days"))
                || focus == Focus.OVERVIEW && contributions.containsKey("sku")) {
            throw invalid(turn, "EVIDENCE_PERIOD");
        }
    }

    /** 推导店铺的支付变化与最大下降贡献，补货数量等用户选定 SKU 后再计算。 */
    private String overview(Map<String, Evidence> selected) {
        var totals = ((Statistics) selected.get(STATISTICS.name).data()).statistics();
        var rankings = (Contribution) selected.get(CONTRIBUTION.name).data();
        return sales(Focus.OVERVIEW, totals) + contribution(rankings, null)
                + (selected.containsKey(KNOWLEDGE.name)
                    ? knowledgeSummary(selected) + "可选定一个 SKU 继续核查库存及补货资格。" : "");
    }

    /** 只描述通过来源校验的检索状态，具体制度内容由下方引用原页承担。 */
    private String knowledgeSummary(Map<String, Evidence> selected) {
        var result = ((Knowledge) selected.get(BusinessTool.Kind.KNOWLEDGE.name).data()).knowledge();
        return switch (result.status()) {
            case MATCHED -> "已附上通过权限校验的有效制度引用。";
            case EMPTY -> "当前授权范围内缺少匹配的有效知识证据。";
            case UNAVAILABLE -> "知识检索暂不可用，已核验的业务事实仍可查看。";
        };
    }

    /** 只以同一 SKU、七天窗口和当前有效制度的工具证据生成建议。 */
    private ReplenishmentAdvice.Decision advice(BusinessTurn turn, Map<String, Evidence> selected) {
        var stock = ((Inventory) selected.get(INVENTORY.name).data()).inventory();
        var sales = ((Statistics) selected.get(STATISTICS.name).data()).statistics();
        var contribution = selected.get(CONTRIBUTION.name);
        var units = ((Contribution) contribution.data()).contribution().rows().stream()
                .filter(row -> row.sku().equals(stock.sku())).findFirst().orElse(null);
        boolean sameQuery = stock.sku().equals(contribution.arguments().get("sku"))
                && Integer.valueOf(7).equals(contribution.arguments().get("days"))
                && Integer.valueOf(7).equals(selected.get(STATISTICS.name).arguments().get("days"));
        var current = turn.requireCurrent();
        return ReplenishmentAdvice.evaluate(stock, sales, sameQuery ? units : null, policyMatches(current, selected),
                business.hasPendingReplenishment(current, stock.id()));
    }

    /** 只用当轮同 SKU 的七日支付数据、生效制度和校验后的模拟交期预测断货风险。 */
    private String supplyRisk(BusinessTurn turn, Map<String, Evidence> selected) {
        var inventory = (Inventory) selected.get(INVENTORY.name).data();
        var stock = inventory.inventory();
        var salesFact = selected.get(CONTRIBUTION.name);
        var sales = ((Contribution) salesFact.data()).contribution();
        var quote = ((Supplier) selected.get(SUPPLIER.name).data()).supplier();
        if (!stock.sku().equals(quote.sku()) || !stock.sku().equals(salesFact.arguments().get("sku"))
                || !Integer.valueOf(7).equals(salesFact.arguments().get("days"))
                || !SIMULATED_ANALYSIS_DATE.equals(sales.summary().analysisDate())) {
            throw invalid(turn, "SUPPLY_EVIDENCE_SCOPE");
        }
        String summary = inventory(Focus.COVERAGE, inventory) + knowledgeSummary(selected) + supplierSummary(quote);
        boolean verifiedSales = stock.paidUnits() != null && stock.paidUnits() > 0 && sales.summary().current() != null
                && sales.rows().size() == 1 && sales.rows().getFirst().sku().equals(stock.sku())
                && sales.rows().getFirst().currentUnits() == stock.paidUnits();
        if (!verifiedSales || stock.available() == null || stock.snapshotAt() == null || quote.status() != SupplierStatus.AVAILABLE
                || !policyMatches(turn.requireCurrent(), selected)) {
            return summary + "当前库存、近七日销量、生效制度或交期证据不足，暂无法判断交付前的断货风险。";
        }
        var normalizedStock = BigDecimal.valueOf(stock.available()).multiply(BigDecimal.valueOf(7));
        var sevenDaySales = BigDecimal.valueOf(stock.paidUnits());
        int warning = ReplenishmentAdvice.WARNING_COVERAGE_DAYS;
        boolean belowWarning = normalizedStock.compareTo(sevenDaySales.multiply(BigDecimal.valueOf(warning))) < 0;
        int lead = normalizedStock.compareTo(sevenDaySales.multiply(BigDecimal.valueOf(quote.leadTimeDays())));
        String forecast = lead < 0 ? "若日均销量维持近七日水平，预计在交付前存在断货风险。"
                : lead == 0 ? "按近七日销量估算，库存恰好覆盖交期，销量或交期波动会带来断货风险。"
                : "按近七日销量与模拟交期估算，库存预计可以覆盖本次交期。";
        return summary + "日均销量取自近七日支付 " + stock.paidUnits() + " 件。当前覆盖"
                + (belowWarning ? "低于" : "达到") + "生效模拟制度的 " + warning + " 天预警线。" + forecast
                + "供货能力为模拟参考。实际到货与需求变化仍需核实。";
    }

    /** 在当前授权下读取仍生效的规则版本，要求本轮有效 PDF 引用能绑定同一规则。 */
    private boolean policyMatches(IamSession current, Map<String, Evidence> selected) {
        var knowledge = ((Knowledge) selected.get(KNOWLEDGE.name).data()).knowledge();
        String active = business.activeReplenishmentPolicy(current);
        return active != null && knowledge.references().stream().anyMatch(ref -> active.equals(ref.policyCode()));
    }

    /** 描述外部数据及失败状态，所有字段已由 MCP 适配器复核。 */
    private String supplierSummary(SupplierQuote quote) {
        return switch (quote.status()) {
            case AVAILABLE -> "模拟供应商 " + quote.supplierCode() + " 的交付周期为 " + quote.leadTimeDays()
                    + " 个自然日，每周供应能力为 " + quote.weeklyCapacity() + " 件。";
            case EMPTY -> "当前店铺的模拟供应商目录暂无此 SKU 的供货记录。";
            case UNAVAILABLE -> "供货工具暂不可用，交期和供应能力未核实。";
        };
    }

    /** 使用已验证合计区分无数据和零值，并按照选定焦点组织回答。 */
    private String sales(Focus focus, SalesSummary sales) {
        String range = sales.currentRange().start() + " 至 " + sales.currentRange().end() + "，";
        if (sales.current() == null) {
            return range + "有业务日缺少覆盖，暂无可核验的本期合计。";
        }
        var now = sales.current();
        if (focus == Focus.AMOUNT) {
            return range + "原实付销售额为 ¥" + String.format(Locale.ROOT, "%,.2f", now.amount()) + "。";
        }
        String units = range + "已支付销量 " + now.units() + " 件。";
        if (sales.previous() == null || sales.unitsDelta() == null) {
            return units + "对照期覆盖不足。";
        }
        if (sales.unitsChangePercent() == null) {
            return units + "对照期销量为 0 件，变化率暂无可比基期。";
        }
        return units + "对照期 " + sales.previous().units() + " 件，变化 " + signed(sales.unitsDelta())
                + " 件（" + sales.unitsChangePercent().stripTrailingZeros().toPlainString() + "%）。";
    }

    private String inventory(Focus focus, Inventory evidence) {
        var value = evidence.inventory();
        if (value.available() == null || value.snapshotAt() == null) {
            return value.sku() + " 暂无库存快照。";
        }
        String stock = "库存快照中 " + value.sku() + " 可售 " + value.available() + " 件。";
        return focus != Focus.COVERAGE ? stock : value.coverageDays() == null
                ? stock + "暂无可核验的覆盖天数。"
                : stock + "按近七个完整自然日的日均支付销量估算，可覆盖约 " + value.coverageDays().toPlainString() + " 天。";
    }

    /** 单品证据按实际本期和对照期说明增减。全店证据保留原有下降排名。 */
    private String contribution(Contribution evidence, String sku) {
        var value = evidence.contribution();
        if (value.summary().current() == null || value.summary().previous() == null) {
            return "至少一个周期覆盖不足，暂无可核验的销量下降贡献。";
        }
        if (value.rows().isEmpty()) {
            return sku == null ? "这两个周期中，没有 SKU 的支付销量下降。"
                    : sku + " 在这两个周期内暂无可核验的销量记录。";
        }
        var most = value.rows().getFirst();
        if (sku != null) {
            String change = most.delta() < 0 ? "减少 " + Math.abs(most.delta()) + " 件"
                    : most.delta() > 0 ? "增加 " + most.delta() + " 件" : "持平";
            return most.sku() + " 的支付销量由对照期 " + most.previousUnits() + " 件变为本期 "
                    + most.currentUnits() + " 件，" + change + "。";
        }
        return most.sku() + " 的支付销量下降最多，由 " + most.previousUnits() + " 件变为 "
                + most.currentUnits() + " 件，减少 " + Math.abs(most.delta()) + " 件。";
    }

    private String signed(long value) { return value > 0 ? "+" + value : Long.toString(value); }

    /** 只记录可分类的协议错误，模型正文及伪造的引用不会进入日志。 */
    private AssistantFailure invalid(BusinessTurn turn, String reason) {
        LOG.info("经营答复拒绝 requestId={} check={}", turn.requestId(), reason);
        return turn.reject(AssistantFailure.Reason.INVALID_RESULT);
    }
}
