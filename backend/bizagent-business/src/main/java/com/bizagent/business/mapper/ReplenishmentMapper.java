package com.bizagent.business.mapper;

import com.bizagent.business.api.command.ReplenishmentOperations.Receipt;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 补货规则、同店 SKU 锁点和单据只在业务模块内读写。 */
@Mapper
public interface ReplenishmentMapper {
    String ACTIVE_POLICY = """
            SELECT version_code FROM biz_replenishment_policy
            WHERE tenant_id=#{tenant} AND enabled=TRUE AND (expires_at IS NULL OR expires_at > CURRENT_TIMESTAMP(6))
            """;

    @Select(ACTIVE_POLICY)
    String policy(@Param("tenant") long tenant);

    /** 执行事务持有政策共享锁，审批和建单不跨越并发撤销。 */
    @Select(ACTIVE_POLICY + " FOR SHARE")
    String lockPolicy(@Param("tenant") long tenant);

    /** 锁定同 SKU 的业务和库存记录。所有待到货创建路径使用这一锁点。 */
    @Select("""
            SELECT s.id
            FROM biz_sku s JOIN biz_inventory i
              ON i.tenant_id=s.tenant_id AND i.shop_id=s.shop_id AND i.sku_id=s.id
            WHERE s.tenant_id=#{tenant} AND s.shop_id=#{shop} AND s.code=#{sku} AND s.status='ON_SALE'
            FOR UPDATE
            """)
    Long lockSku(@Param("tenant") long tenant, @Param("shop") long shop, @Param("sku") String sku);

    /** 建议查询与锁内审批复核读取同一份待到货事实。 */
    @Select("""
            SELECT EXISTS(SELECT 1 FROM biz_replenishment_order
                WHERE tenant_id=#{tenant} AND shop_id=#{shop} AND sku_id=#{sku} AND status='PENDING_RECEIPT')
            """)
    boolean pending(@Param("tenant") long tenant, @Param("shop") long shop, @Param("sku") long sku);

    /** 原批准版本唯一定位同店回执。 */
    @Select("""
            SELECT order_no AS number, status, quantity, created_at FROM biz_replenishment_order
            WHERE tenant_id=#{tenant} AND shop_id=#{shop} AND draft_id=#{draft} AND approved_version=#{version}
            """)
    Receipt receipt(@Param("tenant") long tenant, @Param("shop") long shop, @Param("draft") String draft,
                    @Param("version") int version);

    /** 只插入待到货单，库存留待后续入库业务处理。 */
    @Insert("""
            INSERT INTO biz_replenishment_order(order_no,tenant_id,shop_id,sku_id,draft_id,approved_version,quantity)
            VALUES(#{number},#{tenant},#{shop},#{sku},#{draft},#{version},#{quantity})
            """)
    void insert(@Param("number") String number, @Param("tenant") long tenant, @Param("shop") long shop,
                @Param("sku") long sku, @Param("draft") String draft, @Param("version") int version,
                @Param("quantity") long quantity);
}
