package com.bizagent.business.service;

import com.bizagent.business.api.query.LedgerViews.Category;
import com.bizagent.business.api.query.LedgerViews.Order;
import com.bizagent.business.api.query.LedgerViews.OrderDetail;
import com.bizagent.business.api.query.LedgerViews.OrderResponse;
import com.bizagent.business.api.query.LedgerViews.Page;
import com.bizagent.business.api.query.LedgerViews.Product;
import com.bizagent.business.api.query.LedgerViews.ProductDetail;
import com.bizagent.business.mapper.BusinessLedgerMapper;
import com.bizagent.common.error.InvalidRequestException;
import com.bizagent.iam.api.IamSession;
import com.bizagent.iam.api.IamSession.Shop;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

/** 商品与订单只读业务服务。作用域由 IAM 校验后传入。 */
@Service
@Transactional(readOnly = true)
@Profile("local & !demo & !prod & !production")
public class BusinessLedgerService {
    public static final String PRODUCT_READ = "product:read";
    public static final String ORDER_READ = "order:read";
    private static final String ORDER_DETAIL = "order:detail";
    private static final Set<String> PRODUCT_STATES = Set.of("ON_SALE", "OFF_SALE");
    private static final Set<String> ORDER_STATES = Set.of("PENDING", "PAID", "SHIPPED", "COMPLETED", "CANCELLED", "REFUNDED");

    private final BusinessLedgerMapper ledger;

    public BusinessLedgerService(BusinessLedgerMapper ledger) {
        this.ledger = ledger;
    }

    /**
     * 读取本次已校验的店铺分类，为商品过滤提供选项。
     *
     * @param shop 可信当前店铺
     * @return 本店分类列表，按主键排序
     */
    public List<Category> categories(Shop shop) {
        return ledger.categories(shop);
    }

    /**
     * 按商品名、SPU 和 SKU 模糊匹配，分类与状态同时生效。
     * 在同一只读事务内使用相同条件计数和分页。
     *
     * @param shop 可信当前店铺
     * @param keyword 可选搜索词
     * @param state 可选商品状态
     * @param categoryId 可选本店分类主键
     * @param page 页码
     * @param size 每页条数
     * @return 本店 SPU 分页
     * @throws InvalidRequestException 分页、筛选状态或搜索词不合法
     */
    public Page<Product> products(Shop shop, String keyword, String state, Long categoryId, int page, int size) {
        long offset = BusinessReadParameters.offset(page, size);
        String pattern = BusinessReadParameters.pattern(keyword, false);
        String status = BusinessReadParameters.status(state, PRODUCT_STATES);
        long total = ledger.productCount(shop, pattern, status, categoryId);
        List<Product> items = offset < total ? ledger.products(shop, pattern, status, categoryId, offset, size) : List.of();
        return new Page<>(items, total, page, size);
    }

    /**
     * 先确认 SPU 属于当前店铺，再读取其 SKU。两者使用相同租户与店铺条件。
     *
     * @param shop 可信当前店铺
     * @param id 请求的 SPU 主键
     * @return SPU 与 SKU 列表
     * @throws org.springframework.web.server.ResponseStatusException 商品不存在或不在当前范围
     */
    public ProductDetail product(Shop shop, long id) {
        return new ProductDetail(BusinessReadParameters.found(ledger.product(shop, id)), ledger.productSkus(shop, id));
    }

    /**
     * 在下单自然日范围、状态和订单号前缀内分页查单。列表始终采用基础状态投影。
     *
     * @param shop 可信当前店铺
     * @param keyword 可选订单号前缀
     * @param state 可选订单状态
     * @param from 开始自然日，含
     * @param to 结束自然日，含
     * @param page 页码
     * @param size 每页条数
     * @return 本店订单状态分页
     * @throws InvalidRequestException 日期、分页、搜索词或状态非法
     */
    public Page<Order> orders(Shop shop, String keyword, String state, LocalDate from, LocalDate to, int page, int size) {
        long offset = BusinessReadParameters.offset(page, size);
        String pattern = BusinessReadParameters.pattern(keyword, true);
        String status = BusinessReadParameters.status(state, ORDER_STATES);
        validateDates(from, to);
        LocalDateTime start = from == null ? null : from.atStartOfDay();
        LocalDateTime end = to == null ? null : to.plusDays(1).atStartOfDay();
        long total = ledger.orderCount(shop, pattern, status, start, end);
        List<Order> items = offset < total ? ledger.orders(shop, pattern, status, start, end, offset, size) : List.of();
        return new Page<>(items, total, page, size);
    }

    /**
     * 读取订单状态。仅当当前有效角色具有明细权限时加载支付事实和订单行，
     * 客服投影不查询或返回财务、客户及订单行字段。
     *
     * @param access IAM 每次请求复核后的当前授权
     * @param tenantId 页面预期租户，仅用于比对
     * @param shopId 页面预期店铺，仅用于比对
     * @param id 请求的订单主键
     * @return 基础订单或含明细的订单
     * @throws org.springframework.security.access.AccessDeniedException 缺少订单权限或预期范围不符
     * @throws org.springframework.web.server.ResponseStatusException 订单不存在或不在当前范围
     */
    public OrderResponse order(IamSession access, Long tenantId, Long shopId, long id) {
        Shop shop = access.requireShop(ORDER_READ, tenantId, shopId);
        Order order = BusinessReadParameters.found(ledger.order(shop, id));
        if (!access.permissions().contains(ORDER_DETAIL)) {
            return order;
        }
        return new OrderDetail(order, ledger.orderPayment(shop, id), ledger.orderLines(shop, id));
    }

    /** 转为半开日期范围前校验 MySQL DATETIME 年份和区间顺序。 */
    private void validateDates(LocalDate from, LocalDate to) {
        if ((from != null && (from.getYear() < 1000 || from.getYear() > 9998))
                || (to != null && (to.getYear() < 1000 || to.getYear() > 9998))
                || (from != null && to != null && from.isAfter(to))) {
            throw new InvalidRequestException("请选择有效的下单日期区间。");
        }
    }
}
