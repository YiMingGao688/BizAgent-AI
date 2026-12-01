package com.bizagent.business.service;

import com.bizagent.business.api.query.BusinessQueries;
import com.bizagent.business.api.query.DashboardSnapshot;
import com.bizagent.business.api.query.DashboardSnapshot.Activity;
import com.bizagent.business.api.query.DashboardSnapshot.Alert;
import com.bizagent.business.api.query.DashboardSnapshot.CategoryShare;
import com.bizagent.business.api.query.DashboardSnapshot.DateRange;
import com.bizagent.business.api.query.DashboardSnapshot.Metric;
import com.bizagent.business.api.query.DashboardSnapshot.ProductRank;
import com.bizagent.business.api.query.DashboardSnapshot.TrendPoint;
import com.bizagent.business.api.query.LedgerViews.Page;
import com.bizagent.business.mapper.BusinessLedgerMapper;
import com.bizagent.business.mapper.BusinessSalesMapper;
import com.bizagent.business.mapper.BusinessSalesMapper.InventoryRow;
import com.bizagent.business.mapper.BusinessSalesMapper.SkuSales;
import com.bizagent.business.mapper.ReplenishmentMapper;
import com.bizagent.common.error.InvalidRequestException;
import com.bizagent.iam.api.IamSession;
import com.bizagent.iam.api.IamSession.Shop;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** 组装 MySQL 支付事实与库存快照。聚合下推数据库，业务窗口、缺失语义和比较由 Java 决定。 */
@Service
@Transactional(readOnly = true)
@Profile("local & !demo & !prod & !production")
public class BusinessReportService implements BusinessQueries {
    private static final LocalDate FIXTURE_DATE = SIMULATED_ANALYSIS_DATE;
    private static final BigDecimal MONEY_ZERO = new BigDecimal("0.00");
    private static final Set<String> INVENTORY_STATES = Set.of("NORMAL", "AT_RISK", "OUT_OF_STOCK", "NO_SALES", "UNKNOWN");

    private final BusinessSalesMapper sales;
    private final BusinessLedgerMapper ledger;
    private final ReplenishmentMapper replenishment;

    public BusinessReportService(BusinessSalesMapper sales, BusinessLedgerMapper ledger, ReplenishmentMapper replenishment) {
        this.sales = sales;
        this.ledger = ledger;
        this.replenishment = replenishment;
    }

    /**
     * 读取当前授权店铺所属租户的生效补货政策，不访问文档或模型服务。
     *
     * @param access 已复核的经营身份
     * @return 当前有效的领域政策版本
     * @throws AccessDeniedException 当前身份缺少店铺经营权限
     */
    @Override
    public String activeReplenishmentPolicy(IamSession access) {
        return replenishment.policy(access.requireShop(IamSession.DASHBOARD_READ, null, null).tenantId());
    }

    /**
     * 按当前已授权店铺和库存证据中的 SKU 查询待到货状态。审批执行仍在写事务中复核。
     * @param access 服务端复核的经营身份
     * @param skuId 当前库存事实对应的 SKU 主键
     * @return 本店该 SKU 已存在待到货单
     * @throws AccessDeniedException 当前库存读取或店铺授权已失效
     */
    @Override
    public boolean hasPendingReplenishment(IamSession access, long skuId) {
        Shop shop = access.requireShop(INVENTORY_READ, null, null);
        return replenishment.pending(shop.tenantId(), shop.id(), skuId);
    }

    /**
     * 按当前店铺精确查找 SKU 及库存，使用固定基准日之前七天的支付事实判断预警。
     *
     * @param access 服务端复核的请求身份
     * @param skuCode 所查 SKU 的店内编码
     * @return 可售量、快照时间、支付销量、覆盖天数和状态
     * @throws AccessDeniedException 缺少本店库存权限
     * @throws InvalidRequestException SKU 编码为空或超长
     * @throws ResponseStatusException SKU 不存在或不在当前范围
     */
    @Override
    public InventoryPosition skuInventory(IamSession access, String skuCode) {
        Shop shop = access.requireShop(INVENTORY_READ, null, null);
        if (skuCode == null || skuCode.isBlank() || skuCode.strip().length() > 40) {
            throw new InvalidRequestException("请输入有效的 SKU 编码。");
        }
        return readInventory(shop, null, skuCode.strip());
    }

    /**
     * 编排本期与相邻等长对照期。金额、订单、销量、客户分别按业务事实汇总，缺失范围不给整期合计。
     *
     * @param access 服务端复核的请求身份
     * @param analysisDate Asia/Shanghai 基准日，排除当天
     * @param days 统计自然日数，支持 1 至 31 天
     * @return 两期合计与缺失日期
     * @throws AccessDeniedException 缺少本店经营数据权限
     * @throws InvalidRequestException 基准日或周期非法
     */
    @Override
    public SalesSummary statistics(IamSession access, LocalDate analysisDate, int days) {
        return summary(access.requireShop(IamSession.DASHBOARD_READ, null, null), window(analysisDate, days));
    }

    /**
     * 取得两期按自然日对齐的支付金额。覆盖日无支付返回零，缺失日返回空值。
     *
     * @param access 服务端复核的请求身份
     * @param analysisDate 排除当天的基准日
     * @param days 统计自然日数
     * @return 按本期日期顺序对齐的两期趋势
     * @throws AccessDeniedException 缺少本店经营数据权限
     * @throws InvalidRequestException 基准日或周期非法
     */
    @Override
    public List<TrendPoint> salesTrend(IamSession access, LocalDate analysisDate, int days) {
        Shop shop = access.requireShop(IamSession.DASHBOARD_READ, null, null);
        Window current = window(analysisDate, days);
        return trend(shop, current, missing(shop, current), missing(shop, current.previous()));
    }

    /**
     * 按 SKU 比较两期支付件数，覆盖不全时保留缺失证据并不给出变化归因。
     *
     * @param access 服务端复核的请求身份
     * @param analysisDate 排除当天的基准日
     * @param days 统计自然日数
     * @return 两期合计及按变化量排序的 SKU 贡献
     * @throws AccessDeniedException 缺少本店经营数据权限
     * @throws InvalidRequestException 基准日或周期非法
     */
    @Override
    public Contributions salesContribution(IamSession access, LocalDate analysisDate, int days) {
        Shop shop = access.requireShop(IamSession.DASHBOARD_READ, null, null);
        Window current = window(analysisDate, days);
        SalesSummary summary = summary(shop, current);
        return new Contributions(summary, contributionRows(summary,
                skus(shop, current, summary.current()), skus(shop, current.previous(), summary.previous())));
    }

    /**
     * 读取与台账共享的工作台快照，包括销量比较、订单原实付事实及实际库存预警。
     *
     * @param access 服务端复核的请求身份
     * @param period 7d、30d 或包含已完成日期的本月
     * @param tenantId 页面预期租户，仅用于比对
     * @param shopId 页面预期店铺，仅用于比对
     * @return 首页使用的模拟数据库快照
     * @throws AccessDeniedException 当前店铺或经营权限不匹配
     * @throws InvalidRequestException 工作台周期非法
     */
    public DashboardSnapshot dashboard(IamSession access, String period, Long tenantId, Long shopId) {
        Shop shop = access.requireShop(IamSession.DASHBOARD_READ, tenantId, shopId);
        int days = switch (period) {
            case "7d" -> 7;
            case "30d" -> 30;
            case "month" -> FIXTURE_DATE.getDayOfMonth() - 1;
            default -> throw new InvalidRequestException("统计周期仅支持 7d、30d 或 month。");
        };
        Window current = window(FIXTURE_DATE, days);
        SalesSummary details = summary(shop, current);
        Totals now = details.current();
        Totals before = details.previous();
        List<SkuSales> skuNow = skus(shop, current, now);
        List<SkuSales> skuBefore = skus(shop, current.previous(), before);
        List<Contribution> contributions = contributionRows(details, skuNow, skuBefore);

        Window inventory = window(FIXTURE_DATE, 7);
        boolean completeInventorySales = missing(shop, inventory).isEmpty();
        var risk = sales.riskSummary(shop, inventory.from(), inventory.to(), completeInventorySales);
        var alerts = sales.riskyInventory(shop, inventory.from(), inventory.to(), completeInventorySales).stream()
                .map(item -> new Alert(item.product() + " " + item.sku(),
                        "库存覆盖 " + position(item).coverageDays() + " 天 · 可售 " + item.available() + " 件",
                        "critical"))
                .toList();
        var activity = ledger.orders(shop, null, null, null, FIXTURE_DATE.atStartOfDay(), 0, 3).stream()
                .map(order -> new Activity("模拟订单 " + order.number(), order.orderedAt().toLocalDate(), "data"))
                .toList();
        var bounds = sales.coverageBounds(shop);
        DateRange datasetRange = bounds == null ? null : new DateRange(bounds.start(), bounds.end());

        return new DashboardSnapshot("SIMULATED_DB", new DashboardSnapshot.Shop(shop.code(), shop.name()), period,
                details.currentRange(), details.previousRange(),
                risk.snapshotAt() == null ? null : risk.snapshotAt().toLocalDate(),
                List.of(
                        metric("sales", now, before, Totals::amount),
                        metric("orders", now, before, total -> BigDecimal.valueOf(total.orders())),
                        metric("customers", now, before, total -> BigDecimal.valueOf(total.customers())),
                        new Metric("stockWarnings", risk.unknown() == 0 && completeInventorySales
                                ? BigDecimal.valueOf(risk.warnings()) : null, null, "COUNT")),
                trend(shop, current, details.missingCurrent(), details.missingPrevious()),
                composition(shop, current, now),
                ranking(skuNow, skuBefore, before != null),
                alerts, activity, new DashboardSnapshot.SourceDetails(details, datasetRange, contributions));
    }

    /**
     * 根据本店 SKU 或商品名及库存状态过滤，先计算完整性和风险，再在数据库内分页。
     *
     * @param shop IAM 已核验的当前店铺
     * @param keyword 可选搜索词
     * @param state 可选库存状态
     * @param page 页码
     * @param size 每页条数
     * @return 本店库存分页
     * @throws InvalidRequestException 分页、搜索词或状态非法
     */
    public Page<InventoryPosition> inventories(Shop shop, String keyword, String state, int page, int size) {
        long offset = BusinessReadParameters.offset(page, size);
        String pattern = BusinessReadParameters.pattern(keyword, false);
        String status = BusinessReadParameters.status(state, INVENTORY_STATES);
        Window current = window(FIXTURE_DATE, 7);
        boolean complete = missing(shop, current).isEmpty();
        long total = sales.inventoryCount(shop, current.from(), current.to(), complete, pattern, status);
        List<InventoryPosition> items = offset < total
                ? sales.inventories(shop, current.from(), current.to(), complete, pattern, status, offset, size)
                .stream().map(this::position).toList()
                : List.of();
        return new Page<>(items, total, page, size);
    }

    /**
     * 按主键读取本店库存详情及七日支付事实。
     *
     * @param shop IAM 已核验的当前店铺
     * @param id 所查 SKU 主键
     * @return 本次授权范围内 SKU 的库存事实
     * @throws ResponseStatusException SKU 不存在或不在当前范围
     */
    public InventoryPosition inventory(Shop shop, long id) {
        return readInventory(shop, id, null);
    }

    /** 两期均从实际覆盖表辨别完整性，合计按订单字段和订单行分别聚合。 */
    private SalesSummary summary(Shop shop, Window current) {
        Window previous = current.previous();
        var missingCurrent = missing(shop, current);
        var missingPrevious = missing(shop, previous);
        Totals now = missingCurrent.isEmpty() ? totals(shop, current) : null;
        Totals before = missingPrevious.isEmpty() ? totals(shop, previous) : null;
        Long delta = now == null || before == null ? null : now.units() - before.units();
        BigDecimal change = delta == null ? null : percent(BigDecimal.valueOf(now.units()), BigDecimal.valueOf(before.units()));
        return new SalesSummary(current.end(), current.range(), previous.range(),
                now, before, delta, change, missingCurrent, missingPrevious);
    }

    /** 订单金额与订单行销量分别聚合，避免多行订单重复计算主单。 */
    private Totals totals(Shop shop, Window period) {
        var orders = sales.totals(shop, period.from(), period.to());
        return new Totals(orders.amount(), orders.orders(), sales.units(shop, period.from(), period.to()), orders.customers());
    }

    /** 明确标识未采集的自然日，避免以不存在的行推断零销售。 */
    private List<LocalDate> missing(Shop shop, Window window) {
        Set<LocalDate> covered = Set.copyOf(sales.coveredDays(shop, window.start(), window.end()));
        return window.start().datesUntil(window.end()).filter(day -> !covered.contains(day)).toList();
    }

    /** SQL 只返回聚合点，Java 按日补足已覆盖的真实零值。 */
    private List<TrendPoint> trend(Shop shop, Window now, List<LocalDate> missingNow, List<LocalDate> missingBefore) {
        Window before = now.previous();
        var currentAmounts = daily(shop, now);
        var priorAmounts = daily(shop, before);
        return IntStream.range(0, now.days()).mapToObj(index -> {
            LocalDate currentDate = now.start().plusDays(index);
            LocalDate priorDate = before.start().plusDays(index);
            return new TrendPoint(currentDate,
                    missingNow.contains(currentDate) ? null : currentAmounts.getOrDefault(currentDate, MONEY_ZERO),
                    priorDate, missingBefore.contains(priorDate) ? null : priorAmounts.getOrDefault(priorDate, MONEY_ZERO));
        }).toList();
    }

    /** 将 SQL 日粒度金额转换为日期索引，供两期趋势按位置对齐。 */
    private Map<LocalDate, BigDecimal> daily(Shop shop, Window window) {
        return sales.dailyAmounts(shop, window.from(), window.to()).stream()
                .collect(Collectors.toMap(BusinessSalesMapper.DailyAmount::day, BusinessSalesMapper.DailyAmount::amount));
    }

    /** 只为完整窗口读取 SKU 汇总，避免把部分事实当作整期销量。 */
    private List<SkuSales> skus(Shop shop, Window window, Totals totals) {
        return totals == null ? List.of() : sales.skuSales(shop, window.from(), window.to());
    }

    /** 合并两期 SKU 并计算变化量，按降幅件数优先返回实际贡献。 */
    private List<Contribution> contributionRows(SalesSummary summary, List<SkuSales> now, List<SkuSales> before) {
        if (summary.current() == null || summary.previous() == null) {
            return List.of();
        }
        var current = index(now);
        var previous = index(before);
        Map<String, SkuSales> names = new LinkedHashMap<>(previous);
        names.putAll(current);
        return names.values().stream().map(sku -> {
            long a = units(current.get(sku.sku()));
            long b = units(previous.get(sku.sku()));
            return new Contribution(sku.sku(), sku.product(), a, b, a - b);
        }).sorted(Comparator.comparingLong(Contribution::delta).thenComparing(Contribution::sku)).toList();
    }

    private long units(SkuSales row) {
        return row == null ? 0 : row.units();
    }

    private Map<String, SkuSales> index(List<SkuSales> rows) {
        return rows.stream().collect(Collectors.toMap(SkuSales::sku, Function.identity()));
    }

    /** 比例分母使用同期订单实付额，与各分类已支付行金额共享口径。 */
    private List<CategoryShare> composition(Shop shop, Window current, Totals total) {
        if (total == null || total.amount().signum() == 0) {
            return List.of();
        }
        return sales.categories(shop, current.from(), current.to()).stream().map(row -> new CategoryShare(
                row.category(), row.amount(), row.amount().multiply(BigDecimal.valueOf(100))
                        .divide(total.amount(), 1, RoundingMode.HALF_UP))).toList();
    }

    /** 使用已按销量排序的 SQL 结果取前五个 SKU，有可比对照量时计算变化率。 */
    private List<ProductRank> ranking(List<SkuSales> now, List<SkuSales> before, boolean comparable) {
        var prior = index(before);
        return now.stream().limit(5).map(row -> new ProductRank(row.sku(), row.product(), "package",
                row.units(), row.amount(), comparable
                ? percent(BigDecimal.valueOf(row.units()), BigDecimal.valueOf(units(prior.get(row.sku())))) : null)).toList();
    }

    /** 从两期合计取同一个指标字段，合计缺失时保留空值。 */
    private Metric metric(String key, Totals now, Totals before, Function<Totals, BigDecimal> field) {
        BigDecimal current = now == null ? null : field.apply(now);
        return new Metric(key, current, percent(current, before == null ? null : field.apply(before)), "PERCENT");
    }

    /** 只对非零且已覆盖的对照期计算环比，零基期和缺失均不生成比率。 */
    private BigDecimal percent(BigDecimal current, BigDecimal previous) {
        return current == null || previous == null || previous.signum() == 0 ? null
                : current.subtract(previous).multiply(BigDecimal.valueOf(100)).divide(previous, 1, RoundingMode.HALF_UP);
    }

    /** 详情和未来工具调用共享同一七日库存投影。 */
    private InventoryPosition readInventory(Shop shop, Long id, String skuCode) {
        Window current = window(FIXTURE_DATE, 7);
        InventoryRow row = sales.inventory(shop, current.from(), current.to(), missing(shop, current).isEmpty(), id, skuCode);
        return position(BusinessReadParameters.found(row));
    }

    /** 覆盖天数在展示时取 2 位小数，状态用 SQL 的原值不等式判定。 */
    private InventoryPosition position(InventoryRow row) {
        BigDecimal days = row.available() == null || row.paidUnits() == null || row.paidUnits() == 0 ? null
                : BigDecimal.valueOf(row.available()).multiply(BigDecimal.valueOf(7))
                .divide(BigDecimal.valueOf(row.paidUnits()), 2, RoundingMode.HALF_UP);
        return new InventoryPosition(row.id(), row.sku(), row.product(), row.specification(), row.available(),
                row.snapshotAt(), row.paidUnits(), days, row.state());
    }

    /** 基准日不纳入统计，任一窗口最长为 31 个自然日。 */
    private Window window(LocalDate analysisDate, int days) {
        if (analysisDate == null || analysisDate.getYear() < 1001 || analysisDate.getYear() > 9998
                || days < 1 || days > 31) {
            throw new InvalidRequestException("请输入有效基准日与 1 至 31 天的统计区间。");
        }
        return new Window(analysisDate.minusDays(days), analysisDate);
    }

    /** start 包含、end 排除，数据库 DATETIME 采用 Asia/Shanghai 墙上时间。 */
    private record Window(LocalDate start, LocalDate end) {
        LocalDateTime from() { return start.atStartOfDay(); }
        LocalDateTime to() { return end.atStartOfDay(); }
        int days() { return (int) java.time.temporal.ChronoUnit.DAYS.between(start, end); }
        Window previous() { return new Window(start.minusDays(days()), start); }
        DateRange range() { return new DateRange(start, end.minusDays(1)); }
    }
}
