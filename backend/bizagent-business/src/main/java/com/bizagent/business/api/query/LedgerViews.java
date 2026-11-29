package com.bizagent.business.api.query;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/** 数据库驱动的只读台账视图。 */
public final class LedgerViews {
    private LedgerViews() {}

    /**
     * @param items 本页数据
     * @param total 匹配总条数
     * @param page 页码
     * @param size 每页上限
     */
    public record Page<T>(List<T> items, long total, int page, int size) {}

    /**
     * @param id 分类主键
     * @param name 本店商品分类名称
     */
    public record Category(long id, String name) {}

    /**
     * @param id 本店 SPU 主键
     * @param code SPU 编码
     * @param name 商品名称
     * @param categoryName 关联本店分类名称
     * @param status 在售或下架
     * @param skuCount 所属 SKU 数
     */
    public record Product(long id, String code, String name, String categoryName, String status, long skuCount) {}

    /**
     * @param id SKU 主键
     * @param code 同店 SKU 编码
     * @param specification 商品规格
     * @param listPrice 标价，人民币元
     * @param status 在售或下架
     */
    public record Sku(long id, String code, String specification, BigDecimal listPrice, String status) {}

    /**
     * @param product SPU 资料
     * @param skus 同店所属 SKU
     */
    public record ProductDetail(Product product, List<Sku> skus) {}

    /** 订单详情按实际授权返回基础状态或含支付和明细的视图。 */
    public sealed interface OrderResponse permits Order, OrderDetail {}

    /**
     * @param id 本店订单主键
     * @param number 同店订单号
     * @param status 当前订单状态
     * @param orderedAt Asia/Shanghai 下单时间
     */
    public record Order(long id, String number, String status, LocalDateTime orderedAt) implements OrderResponse {}

    /**
     * @param paidAt 原支付时间，未支付时为空
     * @param amount 原实付金额，未支付时为空
     */
    public record Payment(LocalDateTime paidAt, BigDecimal amount) {}

    /**
     * @param line 订单内行号
     * @param sku 此行同店 SKU 编码
     * @param name 关联商品名
     * @param quantity 订购件数
     * @param unitPrice 原成交单价
     * @param amount 原行金额
     */
    public record OrderLine(int line, String sku, String name, int quantity,
                            BigDecimal unitPrice, BigDecimal amount) {}

    /**
     * @param order 基础订单事实
     * @param payment 原支付事实
     * @param items 同店订单明细
     */
    public record OrderDetail(Order order, Payment payment, List<OrderLine> items) implements OrderResponse {}
}
