-- 本地确定性数据。四家 V2 店铺复用相同分类、商品、SKU 和订单号以验证隔离。
CREATE TEMPORARY TABLE tmp_biz_shop AS
SELECT id, tenant_id FROM biz_shop
WHERE (tenant_id = 1 AND id IN (11, 12)) OR (tenant_id = 2 AND id IN (21, 22));

INSERT INTO sys_role_permission (role_id, permission_id)
SELECT r.id, p.id
FROM sys_role r CROSS JOIN sys_permission p
WHERE r.tenant_id IN (1, 2) AND (
    (r.code IN ('OPERATOR', 'SUPERVISOR') AND p.code IN ('product:read', 'order:read', 'order:detail', 'inventory:read'))
    OR (r.code = 'SUPPORT' AND p.code = 'order:read')
);

INSERT INTO biz_category (id, tenant_id, shop_id, code, name)
SELECT sh.id * 100 + c.number, sh.tenant_id, sh.id, c.code, c.name
FROM tmp_biz_shop sh CROSS JOIN (
    SELECT 1 AS number, 'DIGITAL' AS code, '数码配件' AS name
    UNION ALL SELECT 2, 'SMART', '智能设备'
    UNION ALL SELECT 3, 'HOME', '家居生活'
    UNION ALL SELECT 4, 'TRAVEL', '出行装备'
) c;

INSERT INTO biz_product (id, tenant_id, shop_id, category_id, code, name, status)
SELECT sh.id * 100 + p.number, sh.tenant_id, sh.id, sh.id * 100 + p.category,
    CONCAT('SPU-', LPAD(p.number, 2, '0')), p.name, IF(p.number = 8, 'OFF_SALE', 'ON_SALE')
FROM tmp_biz_shop sh CROSS JOIN (
    SELECT 1 AS number, 1 AS category, '无线耳机 Pro' AS name
    UNION ALL SELECT 2, 1, '机械键盘 K980'
    UNION ALL SELECT 3, 2, '智能音箱 S3'
    UNION ALL SELECT 4, 2, '无线鼠标 M3'
    UNION ALL SELECT 5, 3, '护眼阅读灯'
    UNION ALL SELECT 6, 3, '磁吸桌面支架'
    UNION ALL SELECT 7, 4, '轻便旅行背包'
    UNION ALL SELECT 8, 4, '便携电源收纳包'
) p;

INSERT INTO biz_sku (id, tenant_id, shop_id, product_id, code, specification, list_price, status)
WITH RECURSIVE sku_sequence(n) AS (
    SELECT 1 UNION ALL SELECT n + 1 FROM sku_sequence WHERE n < 16
)
SELECT p.shop_id * 100 + s.n, p.tenant_id, p.shop_id, p.id,
    CASE WHEN s.n <= 3 THEN CONCAT('SKU-', CHAR(64 + s.n)) ELSE CONCAT('SKU-', LPAD(s.n, 2, '0')) END,
    IF(MOD(s.n, 2) = 1, '标准款', '进阶款'),
    CAST(19.90 + s.n * 10.00 AS DECIMAL(14,2)), p.status
FROM biz_product p JOIN tmp_biz_shop sh ON sh.id = p.shop_id AND sh.tenant_id = p.tenant_id
JOIN sku_sequence s ON (s.n + 1) DIV 2 = p.id - p.shop_id * 100;

INSERT INTO biz_inventory (tenant_id, shop_id, sku_id, available_qty, snapshot_at)
SELECT s.tenant_id, s.shop_id, s.id,
    CASE
        WHEN s.shop_id = 11 AND s.code = 'SKU-A' THEN 20
        WHEN s.shop_id = 11 AND s.code = 'SKU-B' THEN 210
        WHEN s.shop_id = 11 AND s.code = 'SKU-C' THEN 230
        WHEN MOD(s.id, 7) = 0 THEN 0
        WHEN MOD(s.id, 5) = 0 THEN 9
        ELSE 35 + MOD(s.id * 11, 130)
    END,
    '2026-11-27 08:00:00'
FROM biz_sku s JOIN tmp_biz_shop sh ON sh.id = s.shop_id AND sh.tenant_id = s.tenant_id;

-- 10/28 至 11/26，远山奥莱店 11/10 未采集。11/08 已覆盖但无支付成功。
INSERT INTO biz_sales_coverage (tenant_id, shop_id, business_date)
WITH RECURSIVE business_days(n) AS (
    SELECT 0 UNION ALL SELECT n + 1 FROM business_days WHERE n < 29
)
SELECT sh.tenant_id, sh.id, DATE_ADD('2026-10-28', INTERVAL d.n DAY)
FROM tmp_biz_shop sh CROSS JOIN business_days d
WHERE NOT (sh.id = 22 AND d.n = 13);

-- 中间表只服务这次 Flyway 迁移，日槽编号重跑时保持一致。
CREATE TEMPORARY TABLE tmp_biz_orders AS
WITH RECURSIVE slots(n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM slots WHERE n < 38),
base AS (
    SELECT cover.tenant_id, cover.shop_id, cover.business_date, DATEDIFF(cover.business_date, '2026-10-28') AS day_index,
        slots.n AS slot_no
    FROM biz_sales_coverage cover JOIN tmp_biz_shop sh ON sh.tenant_id = cover.tenant_id AND sh.id = cover.shop_id
    CROSS JOIN slots
)
SELECT tenant_id, shop_id, business_date, day_index, slot_no,
    shop_id * 100000 + day_index * 100 + slot_no AS order_id,
    slot_no <= CASE
        WHEN shop_id = 11 AND day_index >= 16 THEN 24
        WHEN shop_id = 12 THEN 20 + day_index DIV 3
        WHEN shop_id = 21 THEN 31 - day_index DIV 3
        WHEN shop_id = 22 AND day_index = 11 THEN 0
        ELSE 22 + MOD(day_index + shop_id, 9)
    END AS paid,
    CASE WHEN shop_id = 11 AND day_index >= 16 AND slot_no <= 24 THEN 1 + (slot_no - 1) DIV 8
         ELSE 1 + MOD(slot_no + day_index * 3, 16) END AS sku_no,
    CASE WHEN shop_id = 11 AND day_index >= 16 AND slot_no <= 24 THEN
      CASE WHEN day_index >= 23 THEN ELT(1 + (slot_no - 1) DIV 8, 120, 400, 320)
           ELSE ELT(1 + (slot_no - 1) DIV 8, 240, 460, 300) END
      ELSE NULL END AS weekly_units
FROM base;

INSERT INTO biz_order (id, tenant_id, shop_id, order_no, customer_ref, status, ordered_at, paid_at, paid_amount)
SELECT f.order_id, f.tenant_id, f.shop_id, CONCAT('BZA-', DATE_FORMAT(f.business_date, '%Y%m%d'), '-', LPAD(f.slot_no, 2, '0')),
    CONCAT('C-', LPAD(MOD(f.day_index * 19 + f.slot_no * 13, 197) + 1, 3, '0')),
    CASE WHEN NOT f.paid THEN IF(MOD(f.slot_no, 2) = 0, 'CANCELLED', 'PENDING')
         WHEN MOD(f.slot_no, 11) = 0 THEN 'REFUNDED'
         WHEN MOD(f.slot_no, 5) = 0 THEN 'SHIPPED'
         WHEN MOD(f.slot_no, 3) = 0 THEN 'PAID' ELSE 'COMPLETED' END,
    TIMESTAMP(f.business_date, MAKETIME(8 + MOD(f.slot_no, 12), MOD(f.slot_no * 11, 60), 0)),
    IF(f.paid, TIMESTAMP(f.business_date, MAKETIME(8 + MOD(f.slot_no, 12), MOD(f.slot_no * 11, 60), 30)), NULL),
    IF(f.paid, 0.00, NULL)
FROM tmp_biz_orders f;

-- 每周 SKU 总量按七天、每天八笔拆分，整除余数分配给前几天和前几笔，保留 PRD 原数值。
INSERT INTO biz_order_item (tenant_id, shop_id, order_id, line_no, sku_id, quantity, unit_price, line_amount)
SELECT f.tenant_id, f.shop_id, f.order_id, 1, s.id, f.units, s.list_price, f.units * s.list_price
FROM (
    SELECT q.*,
        CASE WHEN q.day_units IS NULL THEN 1 + MOD(q.slot_no + q.day_index, 4)
             ELSE q.day_units DIV 8 + (MOD(q.slot_no - 1, 8) < MOD(q.day_units, 8)) END AS units
    FROM (
        SELECT t.*, t.weekly_units DIV 7 + (MOD(t.day_index - 16, 7) < MOD(t.weekly_units, 7)) AS day_units
        FROM tmp_biz_orders t
    ) q
) f
JOIN biz_sku s ON s.tenant_id = f.tenant_id AND s.shop_id = f.shop_id AND s.id = f.shop_id * 100 + f.sku_no;

-- 部分订单有两行，用于验证聚合不重复计算订单数和订单实付。
INSERT INTO biz_order_item (tenant_id, shop_id, order_id, line_no, sku_id, quantity, unit_price, line_amount)
SELECT f.tenant_id, f.shop_id, f.order_id, 2, s.id, 1, s.list_price, s.list_price
FROM tmp_biz_orders f
JOIN biz_sku s ON s.tenant_id = f.tenant_id AND s.shop_id = f.shop_id AND s.id = f.shop_id * 100 + 1 + MOD(f.sku_no + 3, 16)
WHERE NOT (f.shop_id = 11 AND f.day_index >= 16) AND MOD(f.slot_no, 6) = 0;

UPDATE biz_order o
JOIN (
    SELECT tenant_id, shop_id, order_id, SUM(line_amount) AS amount
    FROM biz_order_item GROUP BY tenant_id, shop_id, order_id
) i ON i.tenant_id = o.tenant_id AND i.shop_id = o.shop_id AND i.order_id = o.id
JOIN tmp_biz_orders f ON f.order_id = o.id AND f.tenant_id = o.tenant_id AND f.shop_id = o.shop_id
SET o.paid_amount = i.amount
WHERE f.paid = TRUE;

DROP TEMPORARY TABLE tmp_biz_orders;
DROP TEMPORARY TABLE tmp_biz_shop;
