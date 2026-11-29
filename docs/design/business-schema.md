# 电商台账数据库与查询

`local` 使用 MySQL 8.4.13。V3 创建台账和只读权限项，V4 生成本地模拟事实并给预置角色分配业务权限。V1、V2 的内容及校验值保持原样。 [V3 台账结构](../../backend/bizagent-bootstrap/src/main/resources/db/migration/V3__business_read_schema.sql) · [V4 可复现模拟数据](../../backend/bizagent-bootstrap/src/main/resources/db/local/V4__local_business_fixtures.sql)

```mermaid
erDiagram
    biz_shop ||--o{ biz_category : "下设"
    biz_shop ||--o{ biz_order : "包含订单"
    biz_shop ||--o{ biz_sales_coverage : "记录覆盖日"
    biz_category ||--o{ biz_product : "分类"
    biz_product ||--o{ biz_sku : "拥有规格"
    biz_order ||--o{ biz_order_item : "包含明细"
    biz_sku ||--o{ biz_order_item : "出现在"
    biz_sku ||--o| biz_inventory : "当前快照"
    biz_shop {
        bigint id PK
        bigint tenant_id FK
    }
    biz_category {
        bigint id PK
        bigint tenant_id FK
        bigint shop_id FK
        varchar code
        varchar name
    }
    biz_product {
        bigint id PK
        bigint tenant_id FK
        bigint shop_id FK
        bigint category_id FK
        varchar code
        varchar name
        varchar status
    }
    biz_sku {
        bigint id PK
        bigint tenant_id FK
        bigint shop_id FK
        bigint product_id FK
        varchar code
        varchar specification
        decimal list_price
        varchar status
    }
    biz_order {
        bigint id PK
        bigint tenant_id FK
        bigint shop_id FK
        varchar order_no
        varchar customer_ref
        varchar status
        datetime ordered_at
        datetime paid_at
        decimal paid_amount
    }
    biz_order_item {
        bigint tenant_id PK,FK
        bigint shop_id PK,FK
        bigint order_id PK,FK
        smallint line_no PK
        bigint sku_id FK
        int quantity
        decimal unit_price
        decimal line_amount
    }
    biz_inventory {
        bigint tenant_id PK,FK
        bigint shop_id PK,FK
        bigint sku_id PK,FK
        int available_qty
        datetime snapshot_at
    }
    biz_sales_coverage {
        bigint tenant_id PK,FK
        bigint shop_id PK,FK
        date business_date PK
    }
```

- `biz_shop` 沿用 IAM 店铺结构。各台账保存租户和店铺归属，复合外键校验商品分类、SKU 所属商品、订单明细的主单与 SKU。分类、SPU、SKU、订单号按店铺范围唯一。 [IAM 关系图](iam-schema.md)
- `ordered_at`、`paid_at`、`snapshot_at` 以 `Asia/Shanghai` 本地时间存入 `DATETIME`，统计使用包含起点、排除终点的自然日窗口。金额用 `DECIMAL(14,2)`，Java 使用 `BigDecimal`。
- `biz_sales_coverage` 是独立的店铺采集日历。已覆盖但无支付记录时金额及件数为零，覆盖缺口在趋势中显示为空点，包含缺失日的本期或对照期合计为空。
- 支付金额、支付订单和客户数在主单粒度聚合。支付销量、分类和 SKU 数据按同范围订单行聚合。退款状态保留原支付事实，模拟客户标识只在授权店铺内做 `COUNT(DISTINCT customer_ref)`，订单响应里省略该标识。
- 每店每 SKU 保留一条当前库存快照。最近七个完整自然日有销量时，按未舍入的覆盖天数判定是否低于 3 天。缺少快照或销量覆盖信息时标记数据缺失。

## 接口

表中接口均为 `GET`。`local` 按有效 Session 核验角色和当前店铺。请求中的 `tenantId`、`shopId` 可用于比对页面范围。范围错配返回 403，详情主键不在当前店铺范围时返回 404。分页参数为 `page`、`size`，页码从 1 开始。

| 路径 | 查询参数及响应 | `local` 所需权限 |
| --- | --- | --- |
| `/api/dashboard` | `period=7d/30d/month`，返回工作台合计、两期趋势、分类构成、SKU 排行和库存提醒 | `dashboard:read` |
| `/api/business/categories` | 当前店铺商品分类选项 | `product:read` |
| `/api/business/products` | 商品名、SPU 或 SKU `keyword`，`categoryId`、`state`、分页 | `product:read` |
| `/api/business/products/{id}` | SPU 资料及所属 SKU | `product:read` |
| `/api/business/orders` | 订单号前缀 `keyword`、`state`、下单日期 `from`、`to`（含首尾）、分页 | `order:read` |
| `/api/business/orders/{id}` | 基础状态。拥有 `order:detail` 时附原支付金额、支付时间及订单行 | `order:read`，明细另需 `order:detail` |
| `/api/business/inventory` | SKU 或商品名 `keyword`、库存 `state`、分页 | `inventory:read` |
| `/api/business/inventory/{id}` | SKU 快照、近七日支付销量和风险状态 | `inventory:read` |

运营人员与运营主管可读取授权店铺的工作台和三类台账。客服只可读取授权店铺的订单号、下单时间与状态，租户管理员角色单独存在时无经营权限。匿名 `demo` 仅提供原有静态工作台。

应用内只读接口为 `BusinessQueries`，提供 `skuInventory`、`statistics`、`salesTrend`、`salesContribution`。未来适配器传入服务端 IAM 对本次调用复核得到的 `IamSession`。 [Java 查询契约](../../backend/bizagent-business/src/main/java/com/bizagent/business/api/query/BusinessQueries.java)

## 本机数据与查询计划

两个租户各有两个店铺，共 16 个分类、32 个 SPU、64 个 SKU、4,522 笔订单、5,152 条订单行及 64 条库存快照。模拟日期为 2026-10-28 至 2026-11-26。远山奥莱店 11-08 已覆盖且无支付，11-10 缺少采集记录，形成 119 个实际覆盖店铺日。

星河旗舰店以 2026-11-27 为基准。本期 11-20 至 11-26 实付 ¥35,516.00、168 笔、157 位模拟客户、840 件。对照期 11-13 至 11-19 为 1,000 件，本期减少 160 件（−16%）。SKU-A 减少 120 件，可售 20 件，库存覆盖 1.17 天。

MySQL 8.4.13 在同一模拟库对七日样例执行 `EXPLAIN ANALYZE`。支付查询用 `ix_order_scope_paid_at` 限定 168 笔本店支付记录，订单行使用主键按店铺及主单关联。按日和按 SKU 分组的临时聚合分别输出 7 行和 3 行。订单首屏由 `ix_order_scope_ordered_at` 反向范围扫描取 10 行。 [MySQL EXPLAIN 官方说明](https://dev.mysql.com/doc/refman/8.4/en/explain.html)

| 查询 | 单次 SQL 实测 |
| --- | ---: |
| 订单实付、已支付单数及客户去重 | 0.302 ms |
| 已支付订单行销量 | 0.356 ms |
| 按日趋势 | 0.288 ms |
| SKU 销量与行金额 | 0.616 ms |
| 订单首屏 | 0.0294 ms |

以上为 `EXPLAIN ANALYZE` 根节点计时。完整输出位于本机 `backend/target/business-query-plan.txt`。

本机随后从前端同源入口测量七日工作台接口。5 个独立登录会话各预热一次，再记录合计 50 次成功请求，逐次核对 840 件。P50 为 58.9 ms，P95 为 72.3 ms，最大值为 86.1 ms。结果位于 `backend/target/dashboard-local-timing.json`。

## 从工作台到图表

1. 周期或授权范围变化后，`dashboardStore.load` 请求 `GET /api/dashboard`，并丢弃已取消请求的响应。 [工作台 Store](../../frontend/src/features/dashboard/dashboardStore.ts)
2. `SessionAccessFilter` 复核账号及选定店铺，将可信 `IamSession` 交给 `DashboardLocalController.getDashboard`。 [Session 过滤器](../../backend/bizagent-iam/src/main/java/com/bizagent/iam/security/SessionAccessFilter.java)
3. `BusinessReportService.dashboard` 校验经营权限与预期范围，按固定基准日生成两个等长自然日窗口。 [经营统计服务](../../backend/bizagent-business/src/main/java/com/bizagent/business/service/BusinessReportService.java)
4. Mapper 在 MySQL 内执行 `totals`、`units`、`dailyAmounts`、`categories` 等聚合。服务将合计及库存风险装配为 `DashboardSnapshot`，由 Spring MVC 返回 JSON。 [聚合 SQL](../../backend/bizagent-business/src/main/resources/mapper/business/BusinessSalesMapper.xml)
5. Vue 将同一份趋势数据交给 ECharts 与可展开的日金额表。销售构成组件消费同一快照的分类聚合。 [趋势组件](../../frontend/src/components/business/SalesTrendChart.vue)
