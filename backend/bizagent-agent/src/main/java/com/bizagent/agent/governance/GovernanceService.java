package com.bizagent.agent.governance;

import com.bizagent.agent.config.AssistantModels;
import com.bizagent.agent.config.AssistantModels.Spec;
import com.bizagent.agent.mapper.GovernanceMapper;
import com.bizagent.agent.mapper.GovernanceMapper.StageRow;
import com.bizagent.agent.mapper.GovernanceMapper.TraceRow;
import com.bizagent.agent.mapper.GovernanceMapper.UsageRow;
import com.bizagent.iam.api.IamRequestAccess;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

/** 管理只读投影。路由策略属于可信租户，调用统计与调试始终限于已授权店铺。 */
@Service
@Profile("local & !demo & !prod & !production")
public class GovernanceService {
    private static final int DISPLAY_LIMIT = 10_000;
    private final GovernanceMapper db;
    private final AssistantModels models;
    private final ModelRouter router;

    GovernanceService(GovernanceMapper db, AssistantModels models, ModelRouter router) {
        this.db = db;
        this.models = models;
        this.router = router;
    }

    /**
     * 用真实台账显示最近七天的已发送调用、可用计量和当前策略。
     * @param access 当前请求的 IAM 授权复核入口
     * @param tenant 页面预期租户，仅用于错配检测
     * @param shop 页面预期店铺，仅用于错配检测
     * @param simulated 是否查阅测试记录，真、假计量不合并
     * @return 模型配置安全摘要、统计和当前店铺追踪列表
     * @throws org.springframework.security.access.AccessDeniedException 当前授权或范围不匹配
     */
    public Overview overview(IamRequestAccess access, long tenant, long shop, boolean simulated) {
        var range = access.current().requireShop(ModelRouter.MANAGE, tenant, shop);
        var since = Instant.now().minus(Duration.ofDays(7));
        var sampled = db.sample(range.tenantId(), range.id(), since, simulated);
        var used = sampled.stream().limit(DISPLAY_LIMIT).toList();
        var dates = used.stream().collect(Collectors.groupingBy(UsageRow::usageDay));
        var assets = models.entries().stream().map(entry -> new ListedModel(entry.spec(), entry.ready())).toList();
        var overview = new Overview(assets, router.policy(range.tenantId()), simulated, sampled.size() > DISPLAY_LIMIT,
                summary(used, db.switches(range.tenantId(), range.id(), since, simulated)),
                dates.entrySet().stream().sorted(java.util.Map.Entry.comparingByKey())
                        .map(day -> new Day(day.getKey(), tokens(day.getValue()), costs(day.getValue()))).toList(),
                db.recent(range.tenantId(), range.id(), since));
        access.current().requireShop(ModelRouter.MANAGE, range.tenantId(), range.id());
        return overview;
    }

    /**
     * 查询同店铺 Trace 的阶段、路由候选及供应商计量，按真实开始时刻排列。
     * @param access 当前会话复核入口
     * @param tenant 页面预期租户
     * @param shop 页面预期店铺
     * @param id 服务端签发的追踪 UUID
     * @return 处理时间线和计价快照
     * @throws ResponseStatusException 追踪不在当前授权范围或已经不存在
     */
    public Trace trace(IamRequestAccess access, long tenant, long shop, UUID id) {
        var range = access.current().requireShop(ModelRouter.MANAGE, tenant, shop);
        var row = db.visible(range.tenantId(), range.id(), id.toString());
        if (row == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "追踪记录不可见。");
        var result = new Trace(row, db.stages(range.tenantId(), range.id(), row.id()), db.calls(range.tenantId(), range.id(), row.id()));
        access.current().requireShop(ModelRouter.MANAGE, range.tenantId(), range.id());
        return result;
    }

    /**
     * 管理员变更当前租户首选目录键和路由模式，服务端验证模型能力与可用状态。
     * @param access 当前管理会话
     * @param tenant 页面预期租户
     * @param shop 页面预期店铺
     * @param mode 固定、实验自动或授权手动
     * @param key 已部署模型目录键
     * @return 当前租户生效策略
     * @throws org.springframework.security.access.AccessDeniedException 无管理授权
     */
    public ModelRouter.Policy change(IamRequestAccess access, long tenant, long shop, ModelRouter.Mode mode, String key) {
        var actor = access.current();
        actor.requireShop(ModelRouter.MANAGE, tenant, shop);
        return router.update(actor, mode, key);
    }

    /** 未返回 Token 的调用参与成功率及耗时统计，并单独计数。 */
    private Summary summary(List<UsageRow> calls, long fallbacks) {
        var durations = calls.stream().map(UsageRow::elapsedMs).filter(Objects::nonNull).sorted().toList();
        return new Summary(calls.size(), calls.stream().filter(call -> "OK".equals(call.status())).count(),
                tokens(calls), costs(calls), quantile(durations, .50), quantile(durations, .95), fallbacks);
    }

    /** 优先累加供应商字段；完全未知时字段为空，保留真零值。 */
    private static TokenTotals tokens(List<UsageRow> calls) {
        var in = calls.stream().map(UsageRow::inputTokens).filter(Objects::nonNull).toList();
        var out = calls.stream().map(UsageRow::outputTokens).filter(Objects::nonNull).toList();
        var cached = calls.stream().map(UsageRow::cachedTokens).filter(Objects::nonNull).toList();
        return new TokenTotals(sum(in), sum(out), sum(cached),
                calls.stream().filter(call -> call.inputTokens() == null || call.outputTokens() == null).count());
    }

    /** 不同币种分别聚合，仅使用计量已返回的估价。 */
    private static List<Cost> costs(List<UsageRow> calls) {
        return calls.stream().filter(call -> call.estimatedCost() != null).collect(Collectors.groupingBy(UsageRow::currency,
                        Collectors.reducing(BigDecimal.ZERO, UsageRow::estimatedCost, BigDecimal::add)))
                .entrySet().stream().map(group -> new Cost(group.getKey(), group.getValue()))
                .sorted(Comparator.comparing(Cost::currency)).toList();
    }

    private static Long sum(List<Integer> values) { return values.isEmpty() ? null : values.stream().mapToLong(Integer::longValue).sum(); }

    private static Long quantile(List<Long> values, double ratio) {
        return values.isEmpty() ? null : values.get((int) Math.ceil(values.size() * ratio) - 1);
    }

    /** 仅配置公开字段和就绪状态；Spec 不含客户端及凭据。 */
    public record ListedModel(Spec spec, boolean available) {}
    /** 真实响应报告的输入、输出、缓存及无完整计量的次数。 */
    public record TokenTotals(Long input, Long output, Long cached, long unknownCalls) {}
    /** 当前货币的估计费用。 */
    public record Cost(String currency, BigDecimal amount) {}
    /** 最近七天当前店铺的调用摘要，延迟以毫秒为单位。 */
    public record Summary(long calls, long successes, TokenTotals tokens, List<Cost> costs, Long p50Ms, Long p95Ms, long fallbacks) {}
    /** 按应用业务时区分组的已产生计量。 */
    public record Day(LocalDate date, TokenTotals tokens, List<Cost> costs) {}
    /** 管理页当前授权范围内的安全视图。 */
    public record Overview(List<ListedModel> models, ModelRouter.Policy policy, boolean simulated, boolean truncated,
                           Summary summary, List<Day> trend, List<TraceRow> traces) {}
    /** 同一次分析的阶段和已观测调用，用结构化原因代替供应商错误正文。 */
    public record Trace(TraceRow request, List<StageRow> stages, List<UsageRow> calls) {}
}
