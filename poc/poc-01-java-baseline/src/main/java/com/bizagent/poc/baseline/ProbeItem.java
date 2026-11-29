package com.bizagent.poc.baseline;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/** 模拟台账行，验证 MyBatis-Plus 的映射和最小写入。 */
@TableName("poc_item")
public class ProbeItem {

    /** 隔离库生成的台账主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 服务端认证账号所属租户。 */
    private String tenantId;

    /** 账号已确认授权的店铺。 */
    private String shopId;

    /** 模拟商品编号，同号可在其他受隔离的范围出现。 */
    private String sku;

    /** 供 JSON、聚合及事务验证使用的模拟数量。 */
    private int units;

    public ProbeItem() {
    }

    ProbeItem(String tenantId, String shopId, String sku, int units) {
        this.tenantId = tenantId;
        this.shopId = shopId;
        this.sku = sku;
        this.units = units;
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getTenantId() {
        return tenantId;
    }

    public void setTenantId(String tenantId) {
        this.tenantId = tenantId;
    }

    public String getShopId() {
        return shopId;
    }

    public void setShopId(String shopId) {
        this.shopId = shopId;
    }

    public String getSku() {
        return sku;
    }

    public void setSku(String sku) {
        this.sku = sku;
    }

    public int getUnits() {
        return units;
    }

    public void setUnits(int units) {
        this.units = units;
    }
}
