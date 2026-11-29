package com.bizagent.iam.security;

import com.bizagent.iam.api.IamSession;
import com.bizagent.iam.service.IamAccessService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 提供同源会话资料、CSRF 令牌和受授权约束的范围切换。 */
@RestController
@Profile("local & !demo & !prod & !production")
class SessionScopeController {

    private final IamAccessService access;

    SessionScopeController(IamAccessService access) {
        this.access = access;
    }

    /** 为当前浏览器会话生成登录或状态变更所需的 CSRF 令牌。 */
    @GetMapping("/api/auth/csrf")
    CsrfView csrf(CsrfToken token) {
        return new CsrfView(token.getHeaderName(), token.getToken());
    }

    /** 返回过滤器按当前授权复核的会话资料。 */
    @GetMapping("/api/auth/me")
    IamSession me(@RequestAttribute(IamSession.REQUEST_ATTRIBUTE) IamSession current) {
        return current;
    }

    /** 根据当前租户和角色权限提供显式授权的店铺。 */
    @GetMapping("/api/auth/shops")
    List<IamSession.Shop> shops(@RequestAttribute(IamSession.REQUEST_ATTRIBUTE) IamSession current) {
        current.requirePermission(IamSession.SHOP_READ);
        return current.shops();
    }

    /** 先核对目标成员关系与店铺，再提交新的服务端 Session 范围。 */
    @PostMapping("/api/auth/scope")
    IamSession scope(@AuthenticationPrincipal AccountPrincipal principal, @RequestBody IamSession.Selection requested,
                     HttpServletRequest request) {
        var selected = access.select(principal.userId(), principal.authVersion(), requested);
        SessionAccessFilter.saveSelection(request.getSession(false), selected);
        return selected;
    }

    /** @param headerName 状态变更请求应提交的头名称
     *  @param token 本次签发给当前会话的 CSRF 令牌
     */
    record CsrfView(String headerName, String token) {}
}
