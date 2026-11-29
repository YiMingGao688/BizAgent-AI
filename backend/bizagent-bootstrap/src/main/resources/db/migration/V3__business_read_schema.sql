-- 电商只读台账。复合外键核对明细、SKU 与主单的租户和店铺归属。
CREATE TABLE biz_category (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '分类主键',
    tenant_id BIGINT NOT NULL COMMENT '所属租户',
    shop_id BIGINT NOT NULL COMMENT '所属店铺',
    code VARCHAR(32) NOT NULL COMMENT '店铺内分类编码',
    name VARCHAR(100) NOT NULL COMMENT '分类名称',
    PRIMARY KEY (id),
    UNIQUE KEY uk_category_scope_code (tenant_id, shop_id, code),
    UNIQUE KEY uk_category_scope_id (tenant_id, shop_id, id),
    CONSTRAINT fk_category_shop FOREIGN KEY (tenant_id, shop_id) REFERENCES biz_shop (tenant_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE biz_product (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'SPU 主键',
    tenant_id BIGINT NOT NULL COMMENT '所属租户',
    shop_id BIGINT NOT NULL COMMENT '所属店铺',
    category_id BIGINT NOT NULL COMMENT '同店分类',
    code VARCHAR(40) NOT NULL COMMENT '店铺内 SPU 编码',
    name VARCHAR(120) NOT NULL COMMENT '商品名称',
    status VARCHAR(16) NOT NULL COMMENT 'ON_SALE 在售或 OFF_SALE 下架',
    PRIMARY KEY (id),
    UNIQUE KEY uk_product_scope_code (tenant_id, shop_id, code),
    UNIQUE KEY uk_product_scope_id (tenant_id, shop_id, id),
    KEY ix_product_scope_category (tenant_id, shop_id, category_id),
    CONSTRAINT fk_product_category FOREIGN KEY (tenant_id, shop_id, category_id)
        REFERENCES biz_category (tenant_id, shop_id, id),
    CONSTRAINT ck_product_status CHECK (status IN ('ON_SALE', 'OFF_SALE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE biz_sku (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT 'SKU 主键',
    tenant_id BIGINT NOT NULL COMMENT '所属租户',
    shop_id BIGINT NOT NULL COMMENT '所属店铺',
    product_id BIGINT NOT NULL COMMENT '同店 SPU',
    code VARCHAR(40) NOT NULL COMMENT '店铺内 SKU 编码',
    specification VARCHAR(100) NOT NULL COMMENT '规格',
    list_price DECIMAL(14,2) NOT NULL COMMENT '当前标价，人民币元',
    status VARCHAR(16) NOT NULL COMMENT 'ON_SALE 在售或 OFF_SALE 下架',
    PRIMARY KEY (id),
    UNIQUE KEY uk_sku_scope_code (tenant_id, shop_id, code),
    UNIQUE KEY uk_sku_scope_id (tenant_id, shop_id, id),
    KEY ix_sku_scope_product (tenant_id, shop_id, product_id),
    CONSTRAINT fk_sku_product FOREIGN KEY (tenant_id, shop_id, product_id)
        REFERENCES biz_product (tenant_id, shop_id, id),
    CONSTRAINT ck_sku_price CHECK (list_price >= 0),
    CONSTRAINT ck_sku_status CHECK (status IN ('ON_SALE', 'OFF_SALE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE biz_order (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '订单主键',
    tenant_id BIGINT NOT NULL COMMENT '所属租户',
    shop_id BIGINT NOT NULL COMMENT '归属店铺',
    order_no VARCHAR(48) NOT NULL COMMENT '店铺内订单号',
    customer_ref VARCHAR(48) NOT NULL COMMENT '店铺内稳定的模拟客户标识，只用于去重统计',
    status VARCHAR(16) NOT NULL COMMENT '当前订单状态，与历史支付事实分开',
    ordered_at DATETIME NOT NULL COMMENT '下单时间，Asia/Shanghai',
    paid_at DATETIME NULL COMMENT '首次支付成功时间，Asia/Shanghai，未支付为空',
    paid_amount DECIMAL(14,2) NULL COMMENT '原实付金额，后续退款不覆盖此值',
    PRIMARY KEY (id),
    UNIQUE KEY uk_order_scope_no (tenant_id, shop_id, order_no),
    UNIQUE KEY uk_order_scope_id (tenant_id, shop_id, id),
    KEY ix_order_scope_ordered_at (tenant_id, shop_id, ordered_at),
    KEY ix_order_scope_paid_at (tenant_id, shop_id, paid_at),
    CONSTRAINT fk_order_shop FOREIGN KEY (tenant_id, shop_id) REFERENCES biz_shop (tenant_id, id),
    CONSTRAINT ck_order_status CHECK (status IN ('PENDING', 'PAID', 'SHIPPED', 'COMPLETED', 'CANCELLED', 'REFUNDED')),
    CONSTRAINT ck_order_payment CHECK ((paid_at IS NULL AND paid_amount IS NULL)
        OR (paid_at IS NOT NULL AND paid_amount IS NOT NULL AND paid_amount >= 0 AND paid_at >= ordered_at))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE biz_order_item (
    tenant_id BIGINT NOT NULL COMMENT '同主单所属租户',
    shop_id BIGINT NOT NULL COMMENT '同主单所属店铺',
    order_id BIGINT NOT NULL COMMENT '所属订单',
    line_no SMALLINT NOT NULL COMMENT '订单内行号',
    sku_id BIGINT NOT NULL COMMENT '同店 SKU',
    quantity INT NOT NULL COMMENT '订购件数',
    unit_price DECIMAL(14,2) NOT NULL COMMENT '成交单价快照，人民币元',
    line_amount DECIMAL(14,2) NOT NULL COMMENT '该行金额，已支付订单之和等于原实付金额',
    PRIMARY KEY (tenant_id, shop_id, order_id, line_no),
    KEY ix_order_item_scope_sku (tenant_id, shop_id, sku_id),
    CONSTRAINT fk_item_order FOREIGN KEY (tenant_id, shop_id, order_id)
        REFERENCES biz_order (tenant_id, shop_id, id),
    CONSTRAINT fk_item_sku FOREIGN KEY (tenant_id, shop_id, sku_id)
        REFERENCES biz_sku (tenant_id, shop_id, id),
    CONSTRAINT ck_item_amount CHECK (line_no > 0 AND quantity > 0 AND unit_price >= 0 AND line_amount >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE biz_inventory (
    tenant_id BIGINT NOT NULL COMMENT '所属租户',
    shop_id BIGINT NOT NULL COMMENT '所属店铺',
    sku_id BIGINT NOT NULL COMMENT '同店 SKU',
    available_qty INT NOT NULL COMMENT '当前可售件数',
    snapshot_at DATETIME NOT NULL COMMENT '快照时间，Asia/Shanghai',
    PRIMARY KEY (tenant_id, shop_id, sku_id),
    CONSTRAINT fk_inventory_sku FOREIGN KEY (tenant_id, shop_id, sku_id)
        REFERENCES biz_sku (tenant_id, shop_id, id),
    CONSTRAINT ck_available_qty CHECK (available_qty >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE biz_sales_coverage (
    tenant_id BIGINT NOT NULL COMMENT '所属租户',
    shop_id BIGINT NOT NULL COMMENT '所属店铺',
    business_date DATE NOT NULL COMMENT '该日订单事实已覆盖，Asia/Shanghai 自然日',
    PRIMARY KEY (tenant_id, shop_id, business_date),
    CONSTRAINT fk_coverage_shop FOREIGN KEY (tenant_id, shop_id) REFERENCES biz_shop (tenant_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT INTO sys_permission (code, name) VALUES
    ('product:read', '查看授权店铺商品与 SKU'),
    ('order:read', '查看授权店铺的订单基础状态'),
    ('order:detail', '查看授权店铺的订单金额与明细'),
    ('inventory:read', '查看授权店铺库存');
