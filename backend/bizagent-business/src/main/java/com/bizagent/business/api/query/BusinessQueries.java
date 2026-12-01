package com.bizagent.business.api.query;

import com.bizagent.iam.api.IamSession;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 面向工作台及后续只读适配器的业务查询。身份和当前范围由服务端 IAM 提供。 */
public interface BusinessQueries {
    /** 模拟事实以该日为界，统计窗口止于前一完整自然日。 */
    LocalDate SIMULATED_ANALYSIS_DATE = LocalDate.of(2026, 11, 27);
    /** 读取当前店铺库存快照所需的已注册权限。 */
    String INVENTORY_READ = "inventory:read";

    InventoryPosition skuInventory(IamSession access, String skuCode);
    SalesSummary statistics(IamSession access, LocalDate analysisDate, int days);
    List<DashboardSnapshot.TrendPoint> salesTrend(IamSession access, LocalDate analysisDate, int days);
    Contributions salesContribution(IamSession access, LocalDate analysisDate, int days);

    /** 读取当前租户仍生效的补货规则版本，无有效规则时为空。 */
    String activeReplenishmentPolicy(IamSession access);

    /**
     * 读取已核验 SKU 在当前授权店铺是否存在待到货补货单。
     * @param access 当前经营身份，须拥有本店库存读取权限
     * @param skuId 本轮库存证据中的店内 SKU 主键
     * @return 存在待到货单时为 true
     * @throws org.springframework.security.access.AccessDeniedException 当前库存或店铺授权不成立
     */
    boolean hasPendingReplenishment(IamSession access, long skuId);

    /**
     * @param id 当前范围 SKU 主键
     * @param sku SKU 编码
     * @param product 商品名称
     * @param specification SKU 规格
     * @param available 可售件数，快照缺失时为空
     * @param snapshotAt Asia/Shanghai 库存快照时间
     * @param paidUnits 近七个完整自然日销量，范围缺失时为空
     * @param coverageDays 展示用覆盖天数，证据缺失或零销量时为空
     * @param state 已按精确阈值计算的库存状态
     */
    record InventoryPosition(long id, String sku, String product, String specification, Integer available,
                             LocalDateTime snapshotAt, Long paidUnits, BigDecimal coverageDays, String state) {}

    /**
     * @param amount 按支付成功时间汇总的订单原实付金额
     * @param orders 已支付订单数
     * @param units 已支付订单行件数
     * @param customers 本店有支付的模拟客户去重数
     */
    record Totals(BigDecimal amount, long orders, long units, long customers) {}

    /**
     * @param analysisDate 排除在统计区间之外的 Asia/Shanghai 基准日
     * @param currentRange 本期日期
     * @param previousRange 相邻等长对照期
     * @param current 本期合计，覆盖缺失时为空
     * @param previous 对照期合计，覆盖缺失时为空
     * @param unitsDelta 支付件数的本期减对照期
     * @param unitsChangePercent 非零对照期下的支付件数变化率
     * @param missingCurrent 本期缺失日
     * @param missingPrevious 对照期缺失日
     */
    record SalesSummary(LocalDate analysisDate, DashboardSnapshot.DateRange currentRange,
                        DashboardSnapshot.DateRange previousRange, Totals current, Totals previous,
                        Long unitsDelta, BigDecimal unitsChangePercent, List<LocalDate> missingCurrent, List<LocalDate> missingPrevious) {}

    /**
     * @param sku SKU 编码
     * @param product 商品名称
     * @param currentUnits 本期已支付件数
     * @param previousUnits 对照期已支付件数
     * @param delta 本期减对照期的件数
     */
    record Contribution(String sku, String product, long currentUnits, long previousUnits, long delta) {}

    /**
     * @param summary 两期边界、合计和覆盖信息
     * @param rows 有可比数据时返回销量变化明细
     */
    record Contributions(SalesSummary summary, List<Contribution> rows) {}
}
