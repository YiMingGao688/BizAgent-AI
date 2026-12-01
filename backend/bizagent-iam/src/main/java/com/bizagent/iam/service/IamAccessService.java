package com.bizagent.iam.service;

import com.bizagent.common.error.InvalidRequestException;
import com.bizagent.iam.api.IamAuthority;
import com.bizagent.iam.api.IamSession;
import com.bizagent.iam.api.IamSession.Role;
import com.bizagent.iam.api.IamSession.Selection;
import com.bizagent.iam.api.IamSession.Shop;
import com.bizagent.iam.api.IamSession.Tenant;
import com.bizagent.iam.mapper.IamScopeMapper;
import com.bizagent.iam.mapper.IamUserMapper;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.CredentialsExpiredException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashSet;
import java.util.Collection;
import java.util.List;
import java.util.Set;

/** 用 MySQL 当前账号和授权数据建立请求级身份快照。 */
@Service
@Profile("local & !demo & !prod & !production")
public class IamAccessService implements IamAuthority {

    private final IamUserMapper users;
    private final IamScopeMapper scopes;

    public IamAccessService(IamUserMapper users, IamScopeMapper scopes) {
        this.users = users;
        this.scopes = scopes;
    }

    /**
     * 每次请求复核账号、身份版本和当前范围。首次访问选取第一个有效租户和店铺，
     * 如果旧范围已撤回则清空相应视图。没有任何可用租户时使原登录会话失效。
     *
     * @param userId 认证主体主键
     * @param authVersion 登录时的账号版本
     * @param current 会话存储的选择，首次访问可为空
     * @return 当前用户及其可访问范围
     * @throws CredentialsExpiredException 账号已禁用、删除、版本已失效或失去全部有效租户
     */
    @Transactional(readOnly = true)
    @Override
    public IamSession current(long userId, int authVersion, Selection current) {
        return resolve(userId, authVersion, current);
    }

    /**
     * 复核账号后校验请求目标属于其租户成员关系和显式店铺授权。
     * 未指定店铺时从目标租户选择首个可访问店铺。
     *
     * @param userId 认证主体主键
     * @param authVersion 登录时的账号版本
     * @param requested 浏览器请求选择的租户和可选店铺
     * @return 可写入会话的新授权视图
     * @throws InvalidRequestException 租户或店铺编号无效
     * @throws AccessDeniedException 目标租户或店铺未获准
     * @throws CredentialsExpiredException 账号、会话版本或全部租户权限已失效
     */
    @Transactional(readOnly = true)
    public IamSession select(long userId, int authVersion, Selection requested) {
        if (requested == null || requested.tenantId() == null || requested.tenantId() <= 0
                || (requested.shopId() != null && requested.shopId() <= 0)) {
            throw new InvalidRequestException("请选择有效的租户和店铺。");
        }
        var access = resolve(userId, authVersion, requested);
        if (access.tenant() == null || (requested.shopId() != null && access.shop() == null)) {
            throw new AccessDeniedException("Access denied");
        }
        return access;
    }

    /**
     * 在草案或执行事务中复核已记录的行动者，给实际授权关系加共享锁。
     * 发起人与批准人来自服务端草案记录，此接口不接受客户端会话或角色声明。
     *
     * @param userId 草案中已持久化的操作者标识
     * @param tenantId 草案归属租户
     * @param shopId 草案归属店铺
     * @param permission 本次业务动作要求的权限
     * @return 当前仍有权在该店铺执行相应业务动作的身份
     * @throws AccessDeniedException 账号、店铺授权或动作权限已收回
     */
    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = AccessDeniedException.class)
    @Override
    public IamSession lockActionGrant(long userId, long tenantId, long shopId, String permission) {
        lockPermission(userId, tenantId, shopId, IamSession.SHOP_READ);
        lockPermission(userId, tenantId, shopId, permission);
        var user = users.findForSession(userId);
        if (user == null) throw new AccessDeniedException("Access denied");
        var view = resolve(userId, user.getAuthVersion(), new Selection(tenantId, shopId));
        view.requireShop(permission, tenantId, shopId);
        return view;
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = AccessDeniedException.class)
    public void lockShopPermissions(IamSession identity, Collection<String> permissions) {
        var shop = identity.requireShop(IamSession.SHOP_READ, null, null);
        lockPermission(identity.userId(), shop.tenantId(), shop.id(), IamSession.SHOP_READ);
        for (String permission : permissions) {
            lockPermission(identity.userId(), shop.tenantId(), shop.id(), permission);
        }
    }

    /** 必须锁到一条实际生效的权威授权，缺少授权时在交付或执行前拒绝。 */
    private void lockPermission(long userId, long tenantId, long shopId, String permission) {
        if (scopes.lockGrant(userId, tenantId, shopId, permission) == null) {
            throw new AccessDeniedException("Access denied");
        }
    }

    /**
     * 记录已认证请求受理时的账号版本。后台任务之后用该版本和原始范围重新复核当前授权。
     * @param userId 同源请求中已认证的账号
     * @param tenantId IAM 验证过的租户
     * @param shopId IAM 验证过的店铺
     * @param permission 受理动作需要的权限
     * @return 可持久化的账号版本，供不依赖会话 Cookie 的后台任务使用
     * @throws AccessDeniedException 功能或数据范围授权已经丢失
     * @throws CredentialsExpiredException 账号不再有效
     */
    @Transactional(readOnly = true)
    @Override
    public int actionVersion(long userId, long tenantId, long shopId, String permission) {
        var user = users.findForSession(userId);
        if (user == null) throw new AccessDeniedException("Access denied");
        int version = user.getAuthVersion();
        resolve(userId, version, new Selection(tenantId, shopId)).requireShop(permission, tenantId, shopId);
        return version;
    }

    /** 先验证登录主体，再按租户成员关系查询权限及店铺，禁用和失效状态优先返回。 */
    private IamSession resolve(long userId, int authVersion, Selection selected) {
        var user = users.findForSession(userId);
        if (user == null || !user.isEnabled() || user.getAuthVersion() != authVersion) {
            throw new CredentialsExpiredException("Session revoked");
        }
        List<Tenant> tenants = List.copyOf(scopes.findTenants(userId));
        if (tenants.isEmpty()) throw new CredentialsExpiredException("Session revoked");
        Tenant tenant = selected == null ? tenants.getFirst()
                : tenants.stream().filter(item -> Long.valueOf(item.id()).equals(selected.tenantId()))
                        .findFirst().orElse(null);
        if (tenant == null) {
            return new IamSession(userId, user.getUsername(), user.getDisplayName(), tenants, null,
                    List.of(), null, List.of(), Set.of());
        }
        var grants = scopes.findGrants(userId, tenant.id());
        var roles = new LinkedHashSet<Role>();
        var permissions = new LinkedHashSet<String>();
        for (var grant : grants) {
            roles.add(new Role(grant.code(), grant.name()));
            if (grant.permission() != null) {
                permissions.add(grant.permission());
            }
        }
        List<Shop> shops = permissions.contains(IamSession.SHOP_READ)
                ? List.copyOf(scopes.findShops(userId, tenant.id())) : List.of();
        Shop shop = selected == null || selected.shopId() == null ? shops.stream().findFirst().orElse(null)
                : shops.stream().filter(item -> item.id() == selected.shopId()).findFirst().orElse(null);
        return new IamSession(userId, user.getUsername(), user.getDisplayName(), tenants, tenant,
                shops, shop, List.copyOf(roles), Set.copyOf(permissions));
    }
}
