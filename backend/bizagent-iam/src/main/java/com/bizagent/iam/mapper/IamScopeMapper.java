package com.bizagent.iam.mapper;

import com.bizagent.iam.api.IamSession.Shop;
import com.bizagent.iam.api.IamSession.Tenant;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 面向登录主体的租户、店铺和角色授权投影查询。 */
@Mapper
public interface IamScopeMapper {

    /** 活跃成员关系来自本人在启用租户内的角色绑定。 */
    @Select("""
            SELECT t.id, t.code, t.name FROM sys_tenant t
            WHERE t.enabled = TRUE AND EXISTS (
                SELECT 1 FROM sys_user_role ur WHERE ur.user_id = #{userId} AND ur.tenant_id = t.id
            )
            AND NOT EXISTS (
                SELECT 1 FROM sys_tenant_member m WHERE m.tenant_id=t.id AND m.user_id=#{userId} AND m.enabled=FALSE
            )
            ORDER BY t.id
            """)
    List<Tenant> findTenants(@Param("userId") long userId);

    /** 店铺必须处于同一租户，且具有显式的用户店铺授权。 */
    @Select("""
            SELECT s.id, s.tenant_id, s.code, s.name
            FROM sys_user_shop us
            JOIN biz_shop s ON s.tenant_id = us.tenant_id AND s.id = us.shop_id
            WHERE us.user_id = #{userId} AND us.tenant_id = #{tenantId} AND s.enabled = TRUE
            ORDER BY s.id
            """)
    List<Shop> findShops(@Param("userId") long userId, @Param("tenantId") long tenantId);

    /** 读取本人的租户角色和权限，保留尚未授予权限的角色。 */
    @Select("""
            SELECT r.code, r.name, p.code AS permission
            FROM sys_user_role ur
            JOIN sys_role r ON r.tenant_id = ur.tenant_id AND r.id = ur.role_id
            LEFT JOIN sys_role_permission rp ON rp.role_id = r.id
            LEFT JOIN sys_permission p ON p.id = rp.permission_id
            WHERE ur.user_id = #{userId} AND ur.tenant_id = #{tenantId}
            ORDER BY r.id, p.id
            """)
    List<RoleGrant> findGrants(@Param("userId") long userId, @Param("tenantId") long tenantId);

    /** 审批和事件交付事务锁住实际授予权限的账号、租户、店铺、角色及授权关系。 */
    @Select("""
            SELECT u.id
            FROM sys_user u JOIN sys_user_shop us ON us.user_id=u.id
            JOIN sys_tenant t ON t.id=us.tenant_id
            LEFT JOIN sys_tenant_member m ON m.tenant_id=t.id AND m.user_id=u.id
            JOIN biz_shop s ON s.tenant_id=us.tenant_id AND s.id=us.shop_id
            JOIN sys_user_role ur ON ur.user_id=u.id AND ur.tenant_id=us.tenant_id
            JOIN sys_role r ON r.tenant_id=ur.tenant_id AND r.id=ur.role_id
            JOIN sys_role_permission rp ON rp.role_id=r.id
            JOIN sys_permission p ON p.id=rp.permission_id
            WHERE u.id=#{userId} AND t.id=#{tenant} AND s.id=#{shop}
              AND u.enabled=TRUE AND t.enabled=TRUE AND s.enabled=TRUE AND p.code=#{permission}
              AND COALESCE(m.enabled,TRUE)=TRUE
            ORDER BY r.id LIMIT 1 FOR SHARE
            """)
    Long lockGrant(@Param("userId") long userId, @Param("tenant") long tenant, @Param("shop") long shop,
                   @Param("permission") String permission);

    /** @param code 租户角色编码
     *  @param name 租户角色显示名
     *  @param permission 已授予的权限码，无权限项时为空
     */
    record RoleGrant(String code, String name, String permission) {}
}
