-- 仅用于隔离 POC，保存可撤销的登录状态及账号所属租户和店铺。
CREATE TABLE poc_account (
    username VARCHAR(64) NOT NULL PRIMARY KEY,
    password_hash VARCHAR(100) NOT NULL,
    tenant_id VARCHAR(32) NOT NULL,
    shop_id VARCHAR(32) NOT NULL,
    enabled BOOLEAN NOT NULL
) ENGINE=InnoDB;

-- 模拟 SKU 台账，用作用域内唯一约束验证查询和事务写入。
CREATE TABLE poc_item (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    tenant_id VARCHAR(32) NOT NULL,
    shop_id VARCHAR(32) NOT NULL,
    sku VARCHAR(32) NOT NULL,
    units INT NOT NULL,
    UNIQUE KEY uq_poc_item_scope (tenant_id, shop_id, sku)
) ENGINE=InnoDB;
