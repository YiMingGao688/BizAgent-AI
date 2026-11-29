package com.bizagent.poc.baseline;

import java.security.Principal;

import org.springframework.http.HttpStatus;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 供真实 HTTP 集成测试使用的最少接口。 */
@RestController
class ProbeController {

    private final ProbeInventoryService inventory;

    ProbeController(ProbeInventoryService inventory) {
        this.inventory = inventory;
    }

    /** 触发会话内延迟创建的 CSRF Token，供登录、登出和写请求回传。 */
    @GetMapping("/api/csrf")
    CsrfView csrf(CsrfToken csrfToken) {
        return new CsrfView(csrfToken.getHeaderName(), csrfToken.getToken());
    }

    /** 以已认证会话作为可信身份读取授权店铺的模拟数据。 */
    @GetMapping("/api/shops/{shopId}/items")
    ProbeInventoryService.ShopSnapshot list(Principal principal, @PathVariable String shopId) {
        return inventory.list(principal.getName(), shopId);
    }

    /** 执行隔离库的一次有授权、经 CSRF 防护的模拟写入。 */
    @PostMapping("/api/shops/{shopId}/items")
    @ResponseStatus(HttpStatus.CREATED)
    ProbeInventoryService.ItemView create(Principal principal, @PathVariable String shopId,
                                          @RequestBody CreateItemRequest request) {
        return inventory.create(principal.getName(), shopId, request.sku(), request.units());
    }

    /**
     * 写请求只提交样例参数，真实租户及店铺授权来自服务器。
     *
     * @param sku 需要写入的模拟商品编号
     * @param units 需要写入的模拟数量
     */
    record CreateItemRequest(String sku, Integer units) {
    }

    /**
     * 给同源测试客户端的 CSRF 传输值。
     *
     * @param headerName 写请求要携带的头名称
     * @param token 当前会话应回传的 Token
     */
    record CsrfView(String headerName, String token) {
    }
}
