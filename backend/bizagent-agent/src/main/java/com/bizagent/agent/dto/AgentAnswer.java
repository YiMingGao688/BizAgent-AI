package com.bizagent.agent.dto;

import com.bizagent.business.api.query.BusinessQueries.Contributions;
import com.bizagent.business.api.query.BusinessQueries.InventoryPosition;
import com.bizagent.business.api.query.BusinessQueries.SalesSummary;
import com.bizagent.business.api.query.DashboardSnapshot.TrendPoint;
import com.bizagent.business.api.query.ReplenishmentAdvice.Decision;
import com.bizagent.knowledge.api.KnowledgeQueries.Search;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 已复核权限并从业务事实投影的单轮 HTTP 结果。
 *
 * @param requestId 服务端本轮标识
 * @param status 答案、澄清或能力边界提示
 * @param summary 服务端仅用已核验证据组织的摘要
 * @param model 实际运行的模型名称与模式
 * @param scope 本轮服务端确认的租户及店铺
 * @param dataSource 模拟业务事实来源
 * @param analysisDate 模拟统计基准日，库存仍显示独立快照时间
 * @param evidence 模型选中且验证通过的工具事实
 * @param executions 本轮真实调度成功的只读工具
 * @param advice 验证业务及知识证据后得到的可选只读补货建议
 * @param focus 已核验的意图分类，供同范围展示追问重查事实
 * @param ui 模型选型经服务端绑定的布局。旧答复或布局校验失败时为空
 */
public record AgentAnswer(String requestId, Status status, String summary, ModelState model, Scope scope,
                          String dataSource, LocalDate analysisDate, List<Evidence> evidence,
                          List<Execution> executions, Decision advice, Focus focus, AgentUi ui) {

    public enum Status { ANSWER, CLARIFY, UNSUPPORTED }

    /** 只允许明确的业务焦点进入后续轮次的上下文装配。 */
    public enum Focus {
        AMOUNT, UNITS, INVENTORY, COVERAGE, TREND, CONTRIBUTION, OVERVIEW,
        KNOWLEDGE, BUSINESS_KNOWLEDGE, REPLENISHMENT, SUPPLIER, SUPPLY_RISK, CLARIFY, UNSUPPORTED
    }

    /** @param mode 可控模型、百炼、DeepSeek 或模型不可用
     *  @param name 实际模型名称，仅供界面标注
     */
    public record ModelState(String mode, String name) {}

    /** @param tenantId 本次请求的可信租户编号
     *  @param tenantName 当前租户名称
     *  @param shopId 本次请求的可信店铺编号
     *  @param shopName 当前店铺名称
     */
    public record Scope(long tenantId, String tenantName, long shopId, String shopName) {}

    /** @param ref 本轮唯一工具事实引用
     *  @param tool 调度成功的白名单工具名
     *  @param arguments 已独立校验的业务参数
     *  @param data 业务查询、企业知识或受信端点校验后的事实
     */
    public record Evidence(String ref, String tool, Map<String, Object> arguments, Data data) {}

    /** @param tool 实际运行的只读工具名
     *  @param arguments 已校验的参数
     *  @param evidenceRef 本次调用登记的事实编号
     */
    public record Execution(String tool, Map<String, Object> arguments, String evidenceRef) {}

    /** 业务 API 提供的事实，同时服务于已绑定的动态视图和固定降级视图。 */
    public sealed interface Data permits Statistics, Inventory, Trend, Contribution, Knowledge, Supplier {}
    /** @param statistics 已按订单支付事实聚合的两期经营数据 */
    public record Statistics(SalesSummary statistics) implements Data {}
    /** @param inventory 所选 SKU 的库存快照和覆盖指标 */
    public record Inventory(InventoryPosition inventory) implements Data {}
    /** @param trend 前后两期按日对齐的支付金额 */
    public record Trend(List<TrendPoint> trend) implements Data {}
    /** @param contribution 两期统计口径以及销量下降贡献排行 */
    public record Contribution(Contributions contribution) implements Data {}
    /** @param knowledge 已复核授权的知识引用或明确的检索降级状态 */
    public record Knowledge(Search knowledge) implements Data {}
    /** @param supplier 本轮同范围 MCP 回执的白名单字段 */
    public record Supplier(SupplierQuote supplier) implements Data {}

    public enum SupplierStatus { AVAILABLE, EMPTY, UNAVAILABLE }

    /** @param status 供应商来源可用、无记录或本轮不可用
     *  @param source 固定的模拟供应商目录版本
     *  @param sku 和当前工具参数一致的 SKU
     *  @param supplierCode 已校验的模拟供应商编号
     *  @param leadTimeDays 模拟交付周期，单位为自然日
     *  @param weeklyCapacity 模拟每周供应能力，单位为件，不代表已承诺或在途数量
     */
    public record SupplierQuote(SupplierStatus status, String source, String sku, String supplierCode,
                                Integer leadTimeDays, Integer weeklyCapacity) {}
}
