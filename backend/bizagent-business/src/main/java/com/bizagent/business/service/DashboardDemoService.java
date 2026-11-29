package com.bizagent.business.service;

import com.bizagent.business.api.query.DashboardSnapshot;
import com.bizagent.business.api.query.DashboardSnapshot.Activity;
import com.bizagent.business.api.query.DashboardSnapshot.Alert;
import com.bizagent.business.api.query.DashboardSnapshot.CategoryShare;
import com.bizagent.business.api.query.DashboardSnapshot.DateRange;
import com.bizagent.business.api.query.DashboardSnapshot.Metric;
import com.bizagent.business.api.query.DashboardSnapshot.ProductRank;
import com.bizagent.business.api.query.DashboardSnapshot.Shop;
import com.bizagent.business.api.query.DashboardSnapshot.TrendPoint;
import com.bizagent.common.error.InvalidRequestException;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.stream.IntStream;

/** 从固定演示资料组装经营工作台。 */
@Service
@Profile("demo & !local & !prod & !production")
public class DashboardDemoService {

    private static final LocalDate BASE_DATE = LocalDate.of(2026, 11, 27);
    private static final Shop SHOP = new Shop("demo-shop", "演示电商店铺");
    private static final int[] RECENT_SALES = {17_500, 21_120, 24_800, 22_400, 28_600, 33_500, 38_500};
    private static final int[] RECENT_ORDERS = {406, 467, 504, 454, 579, 661, 791};
    private static final int[] RECENT_WARNINGS = {9, 10, 10, 11, 11, 13, 12};
    private static final int[] PRIOR_SALES = {15_600, 18_800, 21_000, 19_200, 24_000, 28_000, 34_660};
    private static final int[] PRIOR_ORDERS = {360, 426, 451, 407, 512, 583, 685};
    private static final int[] PRIOR_WARNINGS = {8, 9, 9, 9, 10, 10, 9};
    private static final String[] CATEGORIES = {"数码配件", "智能设备", "家居生活", "其他商品"};
    private static final int[] CATEGORY_SHARES = {427, 284, 169, 120};
    private static final List<ProductSeed> PRODUCT_SEEDS = List.of(
            new ProductSeed("SKU-01", "无线耳机 Pro", "headphones", 321, 291, 1670),
            new ProductSeed("SKU-02", "机械键盘 K980", "keyboard", 223, 213, 1180),
            new ProductSeed("SKU-03", "智能音箱 S3", "speaker", 142, 140, 1800),
            new ProductSeed("SKU-04", "无线鼠标 M3", "mouse", 109, 129, 640),
            new ProductSeed("SKU-05", "快充数据线 C2", "cable", 103, 109, 510));
    private static final List<Alert> ALERTS = List.of(
            new Alert("无线耳机库存低于预警线", "库存快照 · SKU-01", "critical"),
            new Alert("部分商品退货率偏高", "售后异常样例", "warning"),
            new Alert("本周经营报告待生成", "经营分析样例", "neutral"));
    private static final List<Activity> ACTIVITY = List.of(
            new Activity("载入模拟店铺数据", BASE_DATE.minusDays(1), "data"),
            new Activity("更新库存预警样例", BASE_DATE.minusDays(1), "inventory"),
            new Activity("整理经营统计样本", BASE_DATE.minusDays(2), "report"));

    /**
     * 读取选定周期的模拟工作台，对齐相邻等长对照期后聚合支付事实。
     * 客户按周期内的模拟标识去重，库存取本期末日快照。分类金额与趋势金额均与本期总额对齐。
     *
     * @param period 固定周期键 7d、30d 或 month
     * @return 供首页消费的模拟快照和两期数据口径
     * @throws InvalidRequestException 周期键不在允许列表中
     */
    public DashboardSnapshot getSnapshot(String period) {
        return getSnapshot(period, SHOP, 0);
    }

    /**
     * 按通过 IAM 复核的当前店铺生成独立、可重现的经营模拟快照。
     * 基础数量沿用固定样本，支付金额按店铺主键确定系数，使店铺切换可核对。
     *
     * @param period 固定周期键
     * @param shop 已验证店铺的编码及显示名
     * @param fixtureKey 服务端店铺主键，demo 使用零值
     * @return 带 DEMO 来源标记的工作台聚合
     * @throws InvalidRequestException 周期键不受支持
     */
    public DashboardSnapshot getSnapshot(String period, Shop shop, long fixtureKey) {
        int days = switch (period) {
            case "7d" -> 7;
            case "30d" -> 30;
            case "month" -> BASE_DATE.getDayOfMonth() - 1;
            default -> throw new InvalidRequestException("统计周期仅支持 7d、30d 或 month。");
        };
        LocalDate start = BASE_DATE.minusDays(days);
        int amountScale = 100 + Math.floorMod(fixtureKey, 17) * 3;
        List<Day> current = days(start, days, amountScale);
        List<Day> previous = days(start.minusDays(days), days, amountScale);
        Day last = current.getLast();
        Day previousLast = previous.getLast();
        long amount = current.stream().mapToLong(Day::paidCents).sum();
        long previousAmount = previous.stream().mapToLong(Day::paidCents).sum();
        long orders = current.stream().mapToLong(Day::orders).sum();
        long previousOrders = previous.stream().mapToLong(Day::orders).sum();
        int customers = uniqueCustomers(current);
        int previousCustomers = uniqueCustomers(previous);

        return new DashboardSnapshot(
                "DEMO", shop, period, new DateRange(start, last.date()),
                new DateRange(previous.getFirst().date(), previousLast.date()), last.date(),
                List.of(
                        new Metric("sales", money(amount), percent(amount, previousAmount), "PERCENT"),
                        new Metric("orders", BigDecimal.valueOf(orders), percent(orders, previousOrders), "PERCENT"),
                        new Metric("customers", BigDecimal.valueOf(customers), percent(customers, previousCustomers), "PERCENT"),
                        new Metric("stockWarnings", BigDecimal.valueOf(last.warnings()),
                                BigDecimal.valueOf(last.warnings() - previousLast.warnings()), "COUNT")),
                IntStream.range(0, days).mapToObj(index -> {
                    Day today = current.get(index);
                    Day comparison = previous.get(index);
                    return new TrendPoint(today.date(), money(today.paidCents()),
                            comparison.date(), money(comparison.paidCents()));
                }).toList(),
                shares(amount), products(current, previous, amount), ALERTS, ACTIVITY, null);
    }

    /** 为任意已开放窗口提供确定性的日聚合，最近两周使用独立的固定样本。 */
    private List<Day> days(LocalDate start, int count, int amountScale) {
        return IntStream.range(0, count).mapToObj(start::plusDays).map(this::fixtureDay)
                .map(day -> new Day(day.date(), day.paidCents() * amountScale / 100, day.orders(), day.warnings()))
                .toList();
    }

    /** 最近两周使用固定日序列，更早的对照日按日期计算可重复的演示值。 */
    private Day fixtureDay(LocalDate date) {
        int daysAgo = (int) ChronoUnit.DAYS.between(date, BASE_DATE);
        int index = 7 - daysAgo;
        if (index >= 0) {
            return new Day(date, RECENT_SALES[index] * 100L, RECENT_ORDERS[index], RECENT_WARNINGS[index]);
        }
        if (daysAgo <= 14) {
            int prior = 14 - daysAgo;
            return new Day(date, PRIOR_SALES[prior] * 100L, PRIOR_ORDERS[prior], PRIOR_WARNINGS[prior]);
        }
        return new Day(date, (16_200L + (daysAgo * 733L) % 13_000) * 100,
                360 + (daysAgo * 31) % 270, 7 + (daysAgo % 5));
    }

    /** 同一客户可出现在多个日期，只计入所查周期一次。 */
    private int uniqueCustomers(List<Day> days) {
        var identifiers = new HashSet<Integer>();
        for (Day day : days) {
            int base = (int) ChronoUnit.DAYS.between(BASE_DATE.minusDays(64), day.date()) * 326;
            for (int index = 0; index < day.distinctCustomers(); index++) {
                identifiers.add((base + index) % 8000);
            }
        }
        return identifiers.size();
    }

    /** 分类按固定样例比例分配，最后一项吸收不足一分的截断差额。 */
    private List<CategoryShare> shares(long amount) {
        var shares = new ArrayList<CategoryShare>();
        long remainder = amount;
        for (int index = 0; index < CATEGORIES.length; index++) {
            long categoryAmount = index == CATEGORIES.length - 1
                    ? remainder
                    : amount * CATEGORY_SHARES[index] / 1000;
            remainder -= categoryAmount;
            shares.add(new CategoryShare(CATEGORIES[index], money(categoryAmount),
                    BigDecimal.valueOf(CATEGORY_SHARES[index], 1)));
        }
        return List.copyOf(shares);
    }

    /** 每个商品从同一日期范围取得支付销量和金额，并按销量排序。 */
    private List<ProductRank> products(List<Day> current, List<Day> previous, long amount) {
        return PRODUCT_SEEDS.stream().map(seed -> {
            long units = units(current, seed);
            return new ProductRank(seed.sku(), seed.name(), seed.icon(), units,
                    money(amount * seed.amountWeight() / 10_000), percent(units, units(previous, seed)));
        }).sorted(Comparator.comparingLong(ProductRank::units).reversed()).toList();
    }

    /** 将当前与历史样例的每千笔订单销量权重应用到各日，再对周期总量取整。 */
    private long units(List<Day> range, ProductSeed seed) {
        long weightedOrders = range.stream().mapToLong(day ->
                (long) day.orders() * (day.date().isBefore(BASE_DATE.minusDays(7))
                        ? seed.historicalUnits() : seed.recentUnits())).sum();
        return Math.round(weightedOrders / 1000.0);
    }

    /** 金额内部以整数分汇总，传输时精确转换为元。 */
    private BigDecimal money(long cents) {
        return BigDecimal.valueOf(cents, 2);
    }

    /** 按非零基期计算环比百分数。无可比基期时保留空值。 */
    private BigDecimal percent(long current, long previous) {
        if (previous == 0) {
            return null;
        }
        return BigDecimal.valueOf((current - previous) * 100)
                .divide(BigDecimal.valueOf(previous), 1, RoundingMode.HALF_UP);
    }

    /** 只供演示聚合使用的日金额、订单量和预警快照。 */
    private record Day(LocalDate date, long paidCents, int orders, int warnings) {
        int distinctCustomers() {
            return orders - (16 + date.getDayOfWeek().getValue() * 7);
        }
    }

    /** 商品模拟基数，金额权重按万分比，销量权重按每千笔支付订单计。 */
    private record ProductSeed(String sku, String name, String icon, int recentUnits, int historicalUnits, int amountWeight) {
    }
}
