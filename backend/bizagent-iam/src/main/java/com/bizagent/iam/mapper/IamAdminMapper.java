package com.bizagent.iam.mapper;

import com.bizagent.iam.api.IamSession.Role;
import com.bizagent.iam.api.IamSession.Shop;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 管理操作只访问已确认租户的成员和资源，从不查询密码散列。 */
public interface IamAdminMapper {
    String ACCOUNT = """
            SELECT u.id,u.username,u.display_name AS displayName,u.enabled AS loginEnabled,
                   COALESCE(m.enabled,TRUE) AS enabled,COALESCE(m.revision,0) AS revision
            FROM sys_user u LEFT JOIN sys_tenant_member m ON m.user_id=u.id AND m.tenant_id=#{tenant}
            WHERE (m.user_id IS NOT NULL OR EXISTS (
                SELECT 1 FROM sys_user_role ur WHERE ur.tenant_id=#{tenant} AND ur.user_id=u.id
            ))
            """;

    @Select(ACCOUNT + " ORDER BY u.username")
    List<AccountRow> accounts(@Param("tenant") long tenant);

    /** 锁定登录主体，使本租户授权变更与既有审批权限读锁串行化。 */
    @Select(ACCOUNT + " AND u.id=#{id} FOR UPDATE")
    AccountRow lockAccount(@Param("tenant") long tenant, @Param("id") long id);

    @Select("""
            SELECT ur.user_id AS userId,r.code,r.name FROM sys_user_role ur
            JOIN sys_role r ON r.tenant_id=ur.tenant_id AND r.id=ur.role_id WHERE ur.tenant_id=#{tenant}
            ORDER BY r.id
            """)
    List<AccountRole> grants(@Param("tenant") long tenant);

    @Select("SELECT user_id AS userId,shop_id AS shopId FROM sys_user_shop WHERE tenant_id=#{tenant} ORDER BY shop_id")
    List<AccountShop> shops(@Param("tenant") long tenant);

    @Select("SELECT code,name FROM sys_role WHERE tenant_id=#{tenant} AND code IN ('OPERATOR','SUPERVISOR','SUPPORT') ORDER BY id")
    List<Role> editableRoles(@Param("tenant") long tenant);

    @Select("SELECT id,tenant_id,code,name FROM biz_shop WHERE tenant_id=#{tenant} AND enabled=TRUE ORDER BY id")
    List<Shop> editableShops(@Param("tenant") long tenant);

    /** 状态及版本只归当前租户，并保留解除全部角色后的成员标识。 */
    @Insert("""
            INSERT INTO sys_tenant_member(tenant_id,user_id,enabled,revision) VALUES(#{tenant},#{id},#{enabled},1) AS incoming
            ON DUPLICATE KEY UPDATE enabled=incoming.enabled,revision=sys_tenant_member.revision+1
            """)
    void setMember(@Param("tenant") long tenant, @Param("id") long id, @Param("enabled") boolean enabled);

    @Delete("DELETE FROM sys_user_role WHERE tenant_id=#{tenant} AND user_id=#{id}")
    void clearRoles(@Param("tenant") long tenant, @Param("id") long id);

    @Insert("""
            INSERT INTO sys_user_role(user_id,tenant_id,role_id)
            SELECT #{id},tenant_id,id FROM sys_role WHERE tenant_id=#{tenant} AND code=#{code}
            """)
    int grantRole(@Param("tenant") long tenant, @Param("id") long id, @Param("code") String code);

    @Delete("DELETE FROM sys_user_shop WHERE tenant_id=#{tenant} AND user_id=#{id}")
    void clearShops(@Param("tenant") long tenant, @Param("id") long id);

    @Insert("""
            INSERT INTO sys_user_shop(user_id,tenant_id,shop_id)
            SELECT #{id},tenant_id,id FROM biz_shop WHERE tenant_id=#{tenant} AND id=#{shop} AND enabled=TRUE
            """)
    int grantShop(@Param("tenant") long tenant, @Param("id") long id, @Param("shop") long shop);

    /** 仅含列表所需的账号标识、状态和租户版本。 */
    record AccountRow(long id, String username, String displayName, boolean loginEnabled, boolean enabled, int revision) {}
    record AccountRole(long userId, String code, String name) {}
    record AccountShop(long userId, long shopId) {}
}
