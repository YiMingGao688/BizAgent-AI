package com.bizagent.business.web;

import com.bizagent.business.api.query.BusinessQueries.InventoryPosition;
import com.bizagent.business.api.query.LedgerViews.Category;
import com.bizagent.business.api.query.LedgerViews.Order;
import com.bizagent.business.api.query.LedgerViews.OrderResponse;
import com.bizagent.business.api.query.LedgerViews.Page;
import com.bizagent.business.api.query.LedgerViews.Product;
import com.bizagent.business.api.query.LedgerViews.ProductDetail;
import com.bizagent.business.service.BusinessLedgerService;
import com.bizagent.business.service.BusinessReportService;
import com.bizagent.iam.api.IamSession;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

/** 台账只读入口，从已复核的 Session 获取真实租户和店铺。 */
@RestController
@RequestMapping("/api/business")
@Profile("local & !demo & !prod & !production")
class BusinessLedgerController {
    private final BusinessLedgerService ledger;
    private final BusinessReportService reports;

    BusinessLedgerController(BusinessLedgerService ledger, BusinessReportService reports) {
        this.ledger = ledger;
        this.reports = reports;
    }

    /** 供商品列表使用，读取授权范围内分类。 */
    @GetMapping("/categories")
    List<Category> categories(@RequestAttribute(IamSession.REQUEST_ATTRIBUTE) IamSession access,
                              @RequestParam(required = false) Long tenantId,
                              @RequestParam(required = false) Long shopId) {
        return ledger.categories(access.requireShop(BusinessLedgerService.PRODUCT_READ, tenantId, shopId));
    }

    /** 先校验商品权限和预期范围，再执行过滤及分页。 */
    @GetMapping("/products")
    Page<Product> products(@RequestAttribute(IamSession.REQUEST_ATTRIBUTE) IamSession access,
                           @RequestParam(required = false) Long tenantId, @RequestParam(required = false) Long shopId,
                           @RequestParam(required = false) String keyword, @RequestParam(required = false) String state,
                           @RequestParam(required = false) Long categoryId,
                           @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "10") int size) {
        return ledger.products(access.requireShop(BusinessLedgerService.PRODUCT_READ, tenantId, shopId),
                keyword, state, categoryId, page, size);
    }

    /** 读取本店 SPU 及其 SKU。 */
    @GetMapping("/products/{id}")
    ProductDetail product(@RequestAttribute(IamSession.REQUEST_ATTRIBUTE) IamSession access,
                          @RequestParam(required = false) Long tenantId, @RequestParam(required = false) Long shopId,
                          @PathVariable long id) {
        return ledger.product(access.requireShop(BusinessLedgerService.PRODUCT_READ, tenantId, shopId), id);
    }

    /** 分页返回必要的订单状态。支付及明细由详情接口另行授权。 */
    @GetMapping("/orders")
    Page<Order> orders(@RequestAttribute(IamSession.REQUEST_ATTRIBUTE) IamSession access,
                       @RequestParam(required = false) Long tenantId, @RequestParam(required = false) Long shopId,
                       @RequestParam(required = false) String keyword, @RequestParam(required = false) String state,
                       @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to,
                       @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "10") int size) {
        return ledger.orders(access.requireShop(BusinessLedgerService.ORDER_READ, tenantId, shopId),
                keyword, state, from, to, page, size);
    }

    /** 按角色返回基础订单或含金额与订单行的明细。 */
    @GetMapping("/orders/{id}")
    OrderResponse order(@RequestAttribute(IamSession.REQUEST_ATTRIBUTE) IamSession access,
                        @RequestParam(required = false) Long tenantId, @RequestParam(required = false) Long shopId,
                        @PathVariable long id) {
        return ledger.order(access, tenantId, shopId, id);
    }

    /** 对授权店铺 SKU 库存按搜索和风险状态过滤分页。 */
    @GetMapping("/inventory")
    Page<InventoryPosition> inventory(@RequestAttribute(IamSession.REQUEST_ATTRIBUTE) IamSession access,
                                      @RequestParam(required = false) Long tenantId, @RequestParam(required = false) Long shopId,
                                      @RequestParam(required = false) String keyword, @RequestParam(required = false) String state,
                                      @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "10") int size) {
        return reports.inventories(access.requireShop(BusinessReportService.INVENTORY_READ, tenantId, shopId),
                keyword, state, page, size);
    }

    /** 读取本店 SKU 快照和七日风险详情。 */
    @GetMapping("/inventory/{id}")
    InventoryPosition inventoryDetail(@RequestAttribute(IamSession.REQUEST_ATTRIBUTE) IamSession access,
                                      @RequestParam(required = false) Long tenantId, @RequestParam(required = false) Long shopId,
                                      @PathVariable long id) {
        return reports.inventory(access.requireShop(BusinessReportService.INVENTORY_READ, tenantId, shopId), id);
    }
}
