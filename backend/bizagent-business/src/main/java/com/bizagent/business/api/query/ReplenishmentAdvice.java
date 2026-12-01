package com.bizagent.business.api.query;

import com.bizagent.business.api.query.BusinessQueries.Contribution;
import com.bizagent.business.api.query.BusinessQueries.InventoryPosition;
import com.bizagent.business.api.query.BusinessQueries.SalesSummary;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.temporal.ChronoUnit;

/** 根据已核验事实计算模拟补货资格及建议量，供分析与批准版本复算共用。 */
public final class ReplenishmentAdvice {
    private static final int WINDOW = 7;
    /** 当前已批准模拟补货规则的库存覆盖预警线。 */
    public static final int WARNING_COVERAGE_DAYS = 3;
    private static final int TARGET = 7;

    private ReplenishmentAdvice() {}

    /**
     * 以已核验的销量、库存、制度及在途事实计算当前店铺单 SKU 建议。
     *
     * @param stock 实际业务工具取得的库存及近七日支付销量
     * @param sales 已核验的前后两期经营事实
     * @param units 实际同 SKU 的两期销量
     * @param policy 是否检索并确认了当前有效的配套制度
     * @param pending 权威单据查询是否确认该店铺 SKU 已有待到货单
     * @return 可展示的决定和可核验的建议量，无充分证据时建议量为空
     */
    public static Decision evaluate(InventoryPosition stock, SalesSummary sales, Contribution units,
                                    boolean policy, boolean pending) {
        if (pending) {
            return new Decision("PENDING_REPLENISHMENT", null, "同一店铺 SKU 已有待到货单。");
        }
        if (!policy || sales.current() == null || sales.previous() == null || units == null || stock.available() == null
                || stock.snapshotAt() == null || stock.paidUnits() == null || !stock.sku().equals(units.sku())
                || stock.paidUnits() != units.currentUnits()
                || ChronoUnit.DAYS.between(sales.currentRange().start(), sales.currentRange().end()) + 1 != WINDOW
                || !BusinessQueries.SIMULATED_ANALYSIS_DATE.equals(sales.analysisDate())) {
            return new Decision("EVIDENCE_INSUFFICIENT", null,
                    "生效制度、两期销量或库存证据不足，暂无可核验的补货量。");
        }
        if (stock.paidUnits() <= 0) return new Decision("NO_SALES", null, "近七日无支付销量，暂无补货量。");
        var volume = BigDecimal.valueOf(stock.paidUnits());
        var available = BigDecimal.valueOf(stock.available());
        if (available.multiply(BigDecimal.valueOf(WINDOW)).compareTo(volume.multiply(BigDecimal.valueOf(WARNING_COVERAGE_DAYS))) >= 0) {
            return new Decision("COVERED", null, "库存覆盖达到 3 天预警线。");
        }
        long quantity = volume.multiply(BigDecimal.valueOf(TARGET)).divide(BigDecimal.valueOf(WINDOW), 0, RoundingMode.CEILING)
                .subtract(available).max(BigDecimal.ZERO).longValueExact();
        return new Decision("SUGGESTED", quantity, "生效模拟制度的预警线为 3 天，目标覆盖 7 天。按可信业务数据建议补货 "
                + quantity + " 件。");
    }

    /** @param status 只读建议的资格判定结果
     *  @param quantity 符合全部条件时计算的建议件数
     *  @param message 根据可信决定生成的业务说明
     */
    public record Decision(String status, Long quantity, String message) {}
}
