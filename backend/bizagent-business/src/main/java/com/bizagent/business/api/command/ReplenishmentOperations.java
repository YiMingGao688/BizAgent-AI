package com.bizagent.business.api.command;

import com.bizagent.business.api.query.BusinessQueries.Contribution;
import com.bizagent.business.api.query.BusinessQueries.InventoryPosition;
import com.bizagent.business.api.query.BusinessQueries.SalesSummary;
import com.bizagent.business.api.query.DashboardSnapshot.DateRange;
import com.bizagent.iam.api.IamSession;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** 给执行模块的模拟补货领域契约。调用须经过该模块的审批和事务门槛。 */
public interface ReplenishmentOperations {
    Proposal assess(IamSession actor, String sku, String version);
    Receipt create(IamSession actor, String draft, int approvedVersion, Proposal frozen);
    Receipt receipt(long tenant, long shop, String draft, int approvedVersion);

    /**
     * @param skuId 库存事实主键
     * @param sku 原店铺 SKU 编码
     * @param available 可售件数
     * @param snapshot 库存快照时间
     * @param coverageDays 展示用库存覆盖天数
     * @param paidUnits 单 SKU 本期支付件数
     * @param previousPaidUnits 单 SKU 对照期支付件数
     * @param analysisDate 模拟统计基准日
     * @param currentRange 本期统计窗口
     * @param previousRange 等长对照期窗口
     * @param policyVersion 冻结的领域政策版本
     * @param quantity 规则计算的建议件数
     */
    record Proposal(long skuId, String sku, int available, LocalDateTime snapshot, BigDecimal coverageDays,
                    long paidUnits, long previousPaidUnits, LocalDate analysisDate, DateRange currentRange,
                    DateRange previousRange, String policyVersion, long quantity) {
        /** 从经过校验且满足资格的业务记录冻结草案展示与比较字段。 */
        public static Proposal of(InventoryPosition stock, SalesSummary sales, Contribution units, String policyVersion,
                                  long quantity) {
            return new Proposal(stock.id(), stock.sku(), stock.available(), stock.snapshotAt(), stock.coverageDays(),
                    units.currentUnits(), units.previousUnits(), sales.analysisDate(), sales.currentRange(),
                    sales.previousRange(), policyVersion, quantity);
        }

        /** JSON 存储可能归一化小数位数，使用数值比较验证覆盖时长。 */
        public boolean matches(Proposal other) {
            return other != null && skuId == other.skuId && sku.equals(other.sku) && available == other.available
                    && snapshot.equals(other.snapshot) && coverageDays.compareTo(other.coverageDays) == 0
                    && paidUnits == other.paidUnits && previousPaidUnits == other.previousPaidUnits
                    && analysisDate.equals(other.analysisDate) && currentRange.equals(other.currentRange)
                    && previousRange.equals(other.previousRange) && policyVersion.equals(other.policyVersion)
                    && quantity == other.quantity;
        }
    }

    /** @param number 唯一的模拟补货单号
     *  @param status 当前模拟业务状态
     *  @param quantity 实际建单件数
     *  @param createdAt 同事务写入的建单时间
     */
    record Receipt(String number, String status, long quantity, Instant createdAt) {}
}
