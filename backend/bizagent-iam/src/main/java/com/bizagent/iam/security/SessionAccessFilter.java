package com.bizagent.iam.security;

import com.bizagent.iam.api.IamRequestAccess;
import com.bizagent.iam.api.IamSession;
import com.bizagent.iam.service.IamAccessService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.CredentialsExpiredException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.WebUtils;

import java.io.IOException;
import java.util.Objects;
import java.util.UUID;

/** 为每次已认证请求加载当前数据库授权，有旧会话时也执行账号状态检查。 */
final class SessionAccessFilter extends OncePerRequestFilter {

    private static final String SELECTION = "bizagent.selection";

    private final IamAccessService access;
    private final SecurityContextLogoutHandler revokeSession = new SecurityContextLogoutHandler();

    SessionAccessFilter(IamAccessService access) {
        this.access = access;
    }

    /** 写入已通过授权校验的选择。请求体及业务查询不能直接覆盖此值。 */
    static BoundSelection saveSelection(HttpSession session, IamSession view) {
        synchronized (WebUtils.getSessionMutex(session)) {
            var previous = (BoundSelection) session.getAttribute(SELECTION);
            if (view.tenant() != null) {
                var value = new IamSession.Selection(view.tenant().id(), view.shop() == null ? null : view.shop().id());
                if (previous == null || !value.equals(previous.value())) {
                    var changed = new BoundSelection(value, UUID.randomUUID());
                    session.setAttribute(SELECTION, changed);
                    return changed;
                }
            }
            return previous;
        }
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getServletPath();
        if ("POST".equals(request.getMethod()) && ("/api/auth/login".equals(path) || "/api/auth/logout".equals(path))) {
            var session = request.getSession(false);
            if (session != null) {
                // 认证过滤器在下游更换会话 ID 或注销，整个变更用同一个会话互斥对象。
                synchronized (WebUtils.getSessionMutex(session)) {
                    filterWithAccess(request, response, chain);
                }
                return;
            }
        }
        filterWithAccess(request, response, chain);
    }

    /** 绑定当前认证请求，失效登录的回收也与单事件出口串行。 */
    private void filterWithAccess(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof AccountPrincipal principal) {
            var session = request.getSession(false);
            if (session == null) {
                SecurityContextHolder.clearContext();
                response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                return;
            }
            var selected = (BoundSelection) session.getAttribute(SELECTION);
            try {
                var view = access.current(principal.userId(), principal.authVersion(), selected == null ? null : selected.value());
                if (selected == null) {
                    selected = saveSelection(session, view);
                }
                request.setAttribute(IamSession.REQUEST_ATTRIBUTE, view);
                request.setAttribute(IamRequestAccess.REQUEST_ATTRIBUTE, bindRecheck(session, principal, selected));
            } catch (CredentialsExpiredException revoked) {
                synchronized (WebUtils.getSessionMutex(session)) {
                    revokeSession.logout(request, response, authentication);
                }
                response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                return;
            }
        }
        chain.doFilter(request, response);
    }

    /** 捕获登录时的会话和当前选择，供异步的工具线程复核。 */
    private IamRequestAccess bindRecheck(HttpSession session, AccountPrincipal principal, BoundSelection selection) {
        String sessionId = session.getId();
        Object mutex = WebUtils.getSessionMutex(session);
        return new IamRequestAccess() {
            @Override
            public IamSession current() {
                try {
                    verifySession(session, sessionId, selection);
                    var current = access.current(principal.userId(), principal.authVersion(), selection == null ? null : selection.value());
                    verifySession(session, sessionId, selection);
                    return current;
                } catch (CredentialsExpiredException revoked) {
                    throw new AccessDeniedException("Access denied");
                }
            }

            @Override
            public <T> T withBoundSession(java.util.function.Supplier<T> delivery) {
                synchronized (mutex) {
                    verifySession(session, sessionId, selection);
                    return delivery.get();
                }
            }
        };
    }

    /** 注销、重新登录和跨标签页切店均使旧运行失去交付许可。 */
    private void verifySession(HttpSession session, String sessionId, BoundSelection selection) {
        try {
            if (sessionId.equals(session.getId()) && Objects.equals(selection, session.getAttribute(SELECTION))) return;
        } catch (IllegalStateException invalidated) {
            throw new AccessDeniedException("Access denied");
        }
        throw new AccessDeniedException("Access denied");
    }

    /** 连续切出再切回相同店铺时，旧的运行仍持有失效版本。 */
    private record BoundSelection(IamSession.Selection value, UUID version) implements java.io.Serializable {}
}
