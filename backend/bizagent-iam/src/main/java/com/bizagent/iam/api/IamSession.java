package com.bizagent.iam.api;

import org.springframework.security.access.AccessDeniedException;

import java.io.Serializable;
import java.util.List;
import java.util.Set;

/**
 * 已按当前数据库状态复核的单次请求授权视图。
 *
 * @param userId 可信登录主体主键
 * @param username 登录名
 * @param displayName 页面显示名
 * @param tenants 该账号仍有角色绑定的启用租户
 * @param tenant 当前启用且有授权的租户，无有效选择时为空
 * @param shops 当前租户中显式授权的启用店铺
 * @param shop 当前有效店铺，无有效选择时为空
 * @param roles 当前租户角色
 * @param permissions 当前租户有效权限
 */
public record IamSession(long userId, String username, String displayName, List<Tenant> tenants,
                         Tenant tenant, List<Shop> shops, Shop shop, List<Role> roles, Set<String> permissions) {

    public static final String REQUEST_ATTRIBUTE = "bizagent.currentAccess";
    public static final String SHOP_READ = "shop:read";
    public static final String DASHBOARD_READ = "dashboard:read";
    public static final String MANAGE_ACCOUNTS = "iam:manage";

    /** @param id 服务器记录的租户主键
     *  @param code 全局租户编码
     *  @param name 租户显示名
     */
    public record Tenant(long id, String code, String name) {}

    /** @param id 实例内店铺主键
     *  @param tenantId 店铺真实所属租户
     *  @param code 租户内店号
     *  @param name 店铺显示名
     */
    public record Shop(long id, long tenantId, String code, String name) {}

    /** @param code 当前租户内角色编码
     *  @param name 角色显示名
     */
    public record Role(String code, String name) {}

    /** @param tenantId 请求或会话保留的租户选择
     *  @param shopId 请求或会话保留的店铺选择
     */
    public record Selection(Long tenantId, Long shopId) implements Serializable {}

    /** 校验当前租户有指定权限。 */
    public void requirePermission(String permission) {
        if (tenant == null || !permissions.contains(permission)) {
            throw new AccessDeniedException("Access denied");
        }
    }

    /** 业务读取使用当前有效店铺。可选请求编号仅用于比对，不能改动授权范围。 */
    public Shop requireShop(String permission, Long expectedTenantId, Long expectedShopId) {
        requirePermission(permission);
        if (shop == null || shop.tenantId() != tenant.id()
                || (expectedTenantId != null && expectedTenantId != tenant.id())
                || (expectedShopId != null && expectedShopId != shop.id())) {
            throw new AccessDeniedException("Access denied");
        }
        return shop;
    }
}
