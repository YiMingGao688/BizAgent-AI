package com.bizagent.business.api.query;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 固定工作台的只读数据快照。
 *
 * @param source 数据来源标识
 * @param shop 当前统计的模拟店铺
 * @param period 周期选项
 * @param currentRange 本期统计日期范围
 * @param previousRange 对照统计日期范围
 * @param inventoryAsOf 库存预警快照日期
 * @param metrics 首页关键指标
 * @param trend 同一时间口径下的两期趋势
 * @param composition 本期支付金额构成
 * @param products 按本期销量排序的商品
 * @param alerts 当前库存异常，demo 为演示样例
 * @param activity 当前店铺的模拟活动
 * @param sourceDetails 数据库模式的覆盖、销量及贡献，demo 时为空
 */
public record DashboardSnapshot(
        String source, Shop shop, String period, DateRange currentRange, DateRange previousRange,
        LocalDate inventoryAsOf, List<Metric> metrics, List<TrendPoint> trend, List<CategoryShare> composition,
        List<ProductRank> products, List<Alert> alerts, List<Activity> activity, SourceDetails sourceDetails) {

    /**
     * @param summary 统计基准日、两期支付销量与缺失边界
     * @param datasetRange 本店实际覆盖数据的起止自然日
     * @param contributions 两期完整时的 SKU 数量变化
     */
    public record SourceDetails(BusinessQueries.SalesSummary summary, DateRange datasetRange,
                                List<BusinessQueries.Contribution> contributions) {}

    /** @param code 模拟店铺标识
     *  @param name 页面展示名
     */
    public record Shop(String code, String name) {
    }

    /** @param start 首个自然日（含）
     *  @param end 最后一个自然日（含）
     */
    public record DateRange(LocalDate start, LocalDate end) {
    }

    /** @param key 业务指标标识
     *  @param value 当前指标值，金额以元计，证据缺失时为空
     *  @param change 相对对照期的变化，基期为零时为空
     *  @param changeKind 比率 PERCENT 或数量差 COUNT
     */
    public record Metric(String key, BigDecimal value, BigDecimal change, String changeKind) {
    }

    /** @param date 本期日期
     *  @param amount 本期当日支付金额（元），覆盖缺失时为空
     *  @param previousDate 等长对照区间中的对应日期
     *  @param previousAmount 对照日支付金额（元）
     */
    public record TrendPoint(LocalDate date, BigDecimal amount, LocalDate previousDate, BigDecimal previousAmount) {
    }

    /** @param category 商品分类
     *  @param amount 分类支付金额（元）
     *  @param percentage 分类占支付金额的比例（百分数）
     */
    public record CategoryShare(String category, BigDecimal amount, BigDecimal percentage) {
    }

    /** @param sku 商品编号，用于工作台内查找
     *  @param name 商品名称
     *  @param icon 图标白名单键
     *  @param units 本期支付销量
     *  @param amount 本期支付金额（元）
     *  @param change 销量同比较周期的变动百分数
     */
    public record ProductRank(String sku, String name, String icon, long units, BigDecimal amount, BigDecimal change) {
    }

    /** @param title 异常样例名称
     *  @param detail 异常样例来源或范围
     *  @param severity 样例的显示等级
     */
    public record Alert(String title, String detail, String severity) {
    }

    /** @param title 演示数据的准备活动
     *  @param date 固定发生日期
     *  @param type 活动类型
     */
    public record Activity(String title, LocalDate date, String type) {
    }
}
