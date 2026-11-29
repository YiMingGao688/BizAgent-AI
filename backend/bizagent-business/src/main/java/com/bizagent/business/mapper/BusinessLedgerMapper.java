package com.bizagent.business.mapper;

import com.bizagent.business.api.query.LedgerViews.Category;
import com.bizagent.business.api.query.LedgerViews.Order;
import com.bizagent.business.api.query.LedgerViews.OrderLine;
import com.bizagent.business.api.query.LedgerViews.Payment;
import com.bizagent.business.api.query.LedgerViews.Product;
import com.bizagent.business.api.query.LedgerViews.Sku;
import com.bizagent.iam.api.IamSession.Shop;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

/** 台账的分店分页与详情查询。所有 SQL 约束可信租户和店铺。 */
public interface BusinessLedgerMapper {
    List<Category> categories(@Param("shop") Shop shop);

    long productCount(@Param("shop") Shop shop, @Param("keyword") String keyword,
                      @Param("status") String status, @Param("categoryId") Long categoryId);

    List<Product> products(@Param("shop") Shop shop, @Param("keyword") String keyword,
                           @Param("status") String status, @Param("categoryId") Long categoryId,
                           @Param("offset") long offset, @Param("limit") int limit);

    Product product(@Param("shop") Shop shop, @Param("id") long id);

    List<Sku> productSkus(@Param("shop") Shop shop, @Param("id") long id);

    long orderCount(@Param("shop") Shop shop, @Param("keyword") String keyword, @Param("status") String status,
                    @Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    List<Order> orders(@Param("shop") Shop shop, @Param("keyword") String keyword, @Param("status") String status,
                       @Param("from") LocalDateTime from, @Param("to") LocalDateTime to,
                       @Param("offset") long offset, @Param("limit") int limit);

    Order order(@Param("shop") Shop shop, @Param("id") long id);

    /** 支付与行信息只由已有 order:detail 授权的业务服务调用。 */
    Payment orderPayment(@Param("shop") Shop shop, @Param("id") long id);

    List<OrderLine> orderLines(@Param("shop") Shop shop, @Param("id") long id);
}
