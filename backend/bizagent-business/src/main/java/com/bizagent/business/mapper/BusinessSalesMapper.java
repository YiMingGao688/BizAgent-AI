package com.bizagent.business.mapper;

import com.bizagent.iam.api.IamSession.Shop;
import org.apache.ibatis.annotations.Param;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 销售事实按支付时间聚合，库存读取只关联同租户同店铺的 SKU。 */
public interface BusinessSalesMapper {
    /** 查明哪些自然日具有完整事实，以区分缺失与零销量。 */
    List<LocalDate> coveredDays(@Param("shop") Shop shop, @Param("start") LocalDate start,
                                @Param("end") LocalDate end);

    CoverageBounds coverageBounds(@Param("shop") Shop shop);

    /** 在订单粒度统计金额、订单和去重客户，避免多行订单重复计数。 */
    OrderTotals totals(@Param("shop") Shop shop, @Param("from") LocalDateTime from,
                       @Param("to") LocalDateTime to);

    long units(@Param("shop") Shop shop, @Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    List<DailyAmount> dailyAmounts(@Param("shop") Shop shop, @Param("from") LocalDateTime from,
                                   @Param("to") LocalDateTime to);

    List<CategoryAmount> categories(@Param("shop") Shop shop, @Param("from") LocalDateTime from,
                                    @Param("to") LocalDateTime to);

    List<SkuSales> skuSales(@Param("shop") Shop shop, @Param("from") LocalDateTime from,
                           @Param("to") LocalDateTime to);

    long inventoryCount(@Param("shop") Shop shop, @Param("from") LocalDateTime from, @Param("to") LocalDateTime to,
                        @Param("complete") boolean complete, @Param("keyword") String keyword,
                        @Param("state") String state);

    List<InventoryRow> inventories(@Param("shop") Shop shop, @Param("from") LocalDateTime from,
                                    @Param("to") LocalDateTime to, @Param("complete") boolean complete,
                                    @Param("keyword") String keyword, @Param("state") String state,
                                    @Param("offset") long offset, @Param("limit") int limit);

    InventoryRow inventory(@Param("shop") Shop shop, @Param("from") LocalDateTime from,
                           @Param("to") LocalDateTime to, @Param("complete") boolean complete,
                           @Param("id") Long id, @Param("skuCode") String skuCode);

    RiskSummary riskSummary(@Param("shop") Shop shop, @Param("from") LocalDateTime from,
                            @Param("to") LocalDateTime to, @Param("complete") boolean complete);

    List<InventoryRow> riskyInventory(@Param("shop") Shop shop, @Param("from") LocalDateTime from,
                                      @Param("to") LocalDateTime to, @Param("complete") boolean complete);

    /**
     * @param start 首个实际覆盖日
     * @param end 最后一个实际覆盖日
     */
    record CoverageBounds(LocalDate start, LocalDate end) {}

    /**
     * @param amount 原实付额
     * @param orders 支付主单数
     * @param customers 店内去重客户数
     */
    record OrderTotals(BigDecimal amount, long orders, long customers) {}

    /**
     * @param day 支付自然日
     * @param amount 支付金额
     */
    record DailyAmount(LocalDate day, BigDecimal amount) {}

    /**
     * @param category SKU 所属分类
     * @param amount 分类原支付行金额
     */
    record CategoryAmount(String category, BigDecimal amount) {}

    /**
     * @param sku 归属店铺的 SKU
     * @param product 商品名称
     * @param units 支付件数
     * @param amount 原支付行金额
     */
    record SkuSales(String sku, String product, long units, BigDecimal amount) {}

    /**
     * @param id SKU 主键
     * @param sku SKU 编码
     * @param product 商品名称
     * @param specification SKU 规格
     * @param available 库存快照可售量
     * @param snapshotAt 库存快照时间
     * @param paidUnits 七日销量，如事实缺失则为空
     * @param state 未取整判断的状态
     */
    record InventoryRow(long id, String sku, String product, String specification, Integer available,
                        LocalDateTime snapshotAt, Long paidUnits, String state) {}

    /**
     * @param warnings 有销量且覆盖天数低于预警线的 SKU 数
     * @param unknown 资料缺失的 SKU 数
     * @param snapshotAt 最新快照时间
     */
    record RiskSummary(long warnings, long unknown, LocalDateTime snapshotAt) {}
}
