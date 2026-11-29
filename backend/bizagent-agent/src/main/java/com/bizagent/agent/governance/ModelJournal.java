package com.bizagent.agent.governance;

import com.bizagent.agent.config.AssistantModels;
import com.bizagent.agent.mapper.GovernanceMapper;
import com.bizagent.common.telemetry.AiTelemetry;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/** 单库模型用量、预算和追踪。业务事务只读取隔离键，不依赖追踪写入成功。 */
@Service
@DependsOnDatabaseInitialization
@Profile("local & !demo & !prod & !production")
public final class ModelJournal implements AiTelemetry {
    private static final Logger LOG = LoggerFactory.getLogger(ModelJournal.class);
    private static final ZoneId DAY = ZoneId.of("Asia/Shanghai");
    private final GovernanceMapper db;
    private final AssistantModels models;
    private final Environment env;
    private final JsonMapper json;
    private final ExternalTrace external;
    private final TransactionTemplate transaction;
    private final long taskTokens;
    private final long sessionTokens;
    private final long tenantTokens;
    private final Map<Kind, ModelRate> otherPrices;

    ModelJournal(GovernanceMapper db, AssistantModels models, Environment env, JsonMapper json,
                 PlatformTransactionManager manager, ExternalTrace external) {
        this.db = db;
        this.models = models;
        this.env = env;
        this.json = json;
        this.external = external;
        transaction = new TransactionTemplate(manager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        taskTokens = limit("task-tokens", 250_000L);
        sessionTokens = limit("session-tokens", 2_000_000L);
        tenantTokens = limit("tenant-daily-tokens", 12_000_000L);
        var prices = new EnumMap<Kind, ModelRate>(Kind.class);
        for (Kind kind : java.util.List.of(Kind.REWRITE, Kind.EMBEDDING, Kind.RERANK)) {
            try {
                prices.put(kind, ModelRate.knowledge(env, kind));
            } catch (RuntimeException invalid) {
                LOG.warn("invalid model pricing, blocked usage kind={}", kind);
            }
        }
        otherPrices = Map.copyOf(prices);
    }

    @PostConstruct
    void recover() { db.interrupt(); }

    /** {@inheritDoc} */
    @Override
    public void begin(Context context, String origin, Instant started) {
        if (context != null) keep(context, () -> {
            db.begin(context, safe(origin), started);
            return null;
        });
    }

    /** {@inheritDoc} */
    @Override
    public void complete(Context context, String state, Instant started) {
        if (context == null) return;
        var committed = keep(context, () -> db.complete(context, safe(state)) == 1
                ? db.visible(context.tenantId(), context.shopId(), context.traceId()) : null);
        if (committed != null) external.complete(context, committed.origin(), committed.state(), committed.startedAt());
    }

    /** {@inheritDoc} */
    @Override
    public void stage(Context context, String stage, String label, Instant started, String status, String reason) {
        add(context, stage, label, started, status, reason, null);
    }

    /**
     * 保存当前一次路由决策。原因、模式及候选均来自配置或固定枚举。
     * @param context 当前应用追踪
     * @param started 路由开始时间
     * @param selected 实际选择的目录键，拒绝时可空
     * @param reason 路由公开原因
     * @param detail 已脱敏的决策 DTO
     */
    public void route(Context context, Instant started, String selected, String reason, Object detail) {
        add(context, "ROUTE", selected, started, selected == null ? "DENIED" : "OK", reason, json.writeValueAsString(detail));
    }

    /**
     * 路由预估检查。实际出站时仍在事务内重读三层预算。
     * @param context 当前已绑定的任务
     * @param spec 已注册的模型描述
     * @param inputBound 当前消息结构的保守输入上限
     * @return 当下是否有预算承载一次调用
     */
    public boolean affordable(Context context, AssistantModels.Spec spec, int inputBound) {
        if (context == null) return false;
        var rate = spec.price();
        try {
            return fits(db.charged(context, LocalDate.now(DAY), rate.currency(), spec.simulated()),
                    inputBound + 1024, rate.estimate(inputBound, 1024, 0), rate.currency());
        } catch (DataAccessException unavailable) {
            return false;
        }
    }

    /** {@inheritDoc} */
    @Override
    public Ticket reserve(Context context, Kind kind, String model, int inputBound, int outputBound) {
        var start = Instant.now();
        if (context == null || inputBound < 0 || outputBound < 0) throw denied(context, kind, start);
        var entry = kind == Kind.CHAT ? models.entry(model) : null;
        if (kind == Kind.CHAT && entry == null) throw denied(context, kind, start);
        var rate = entry == null ? otherPrices.get(kind) : entry.spec().price();
        if (rate == null) throw denied(context, kind, start);
        var key = new GovernanceMapper.Key();
        var day = start.atZone(DAY).toLocalDate();
        int reserved = Math.addExact(inputBound, outputBound);
        var maximum = rate.estimate(inputBound, outputBound, 0);
        boolean simulated = entry != null && entry.spec().simulated();
        String provider = entry == null ? kind == Kind.REWRITE ? "DEEPSEEK" : "DASHSCOPE" : entry.spec().provider();
        String modelId = entry == null ? safe(model) : entry.spec().modelId();
        try {
            transaction.executeWithoutResult(status -> {
                db.lockBudget(context.tenantId());
                var charged = db.charged(context, day, rate.currency(), simulated);
                if (!fits(charged, reserved, maximum, rate.currency())) throw new BudgetExceeded();
                db.reserve(key, context, kind.name(), provider, modelId, simulated, reserved, maximum, rate.currency(),
                        rate.version(), start, day);
            });
        } catch (DataAccessException unavailable) {
            LOG.warn("model budget unavailable traceId={}", context.traceId());
            throw denied(context, kind, start);
        } catch (BudgetExceeded exceeded) {
            throw denied(context, kind, start);
        }
        stage(context, "BUDGET", kind.name(), start, "OK", null);
        return new Reservation(key.id, context, kind, modelId, start, reserved, maximum, rate);
    }

    /** 明确记载请求出站前的拒绝，只导出固定拒绝原因。 */
    private BudgetExceeded denied(Context context, Kind kind, Instant start) {
        stage(context, "BUDGET", kind.name(), start, "DENIED", "MODEL_BUDGET_EXCEEDED");
        return new BudgetExceeded();
    }

    /** 遥测是安全元数据的旁路写入，出站预算除外，旁路失败不干预业务动作结果。 */
    private <T> T keep(Context context, Supplier<T> save) {
        try {
            return transaction.execute(status -> save.get());
        } catch (RuntimeException unavailable) {
            LOG.warn("trace write unavailable traceId={} category={}", context.traceId(), unavailable.getClass().getSimpleName());
            return null;
        }
    }

    private void add(Context context, String stage, String label, Instant started, String state, String reason, String detail) {
        add(context, stage, label, started, state, reason, detail, null);
    }

    /** 只有按可信范围写入内部时间线的阶段才进入本机异步导出队列。 */
    private void add(Context context, String stage, String label, Instant started, String state, String reason, String detail,
                     Tokens tokens) {
        if (context == null) return;
        Integer inserted = keep(context, () -> db.stage(context, safe(stage), safe(label), started, elapsed(started), safe(state), safe(reason), detail));
        if (Integer.valueOf(1).equals(inserted)) external.stage(context, stage, label, started, state, reason, tokens);
    }

    /** 上限可由部署配置下调，0 表示拒绝。币种不会汇兑或混加。 */
    private boolean fits(GovernanceMapper.Charge used, long tokens, BigDecimal cost, String currency) {
        return tokens <= taskTokens - used.taskTokens() && tokens <= sessionTokens - used.sessionTokens()
                && tokens <= tenantTokens - used.tenantTokens()
                && cost.add(used.taskCost()).compareTo(money(currency, "task", "1")) <= 0
                && cost.add(used.sessionCost()).compareTo(money(currency, "session", "10")) <= 0
                && cost.add(used.tenantCost()).compareTo(money(currency, "tenant-daily", "50")) <= 0;
    }

    private BigDecimal money(String currency, String scope, String fallback) {
        String prefix = "bizagent.governance.budget." + scope + "-" + currency.toLowerCase(java.util.Locale.ROOT);
        return env.getProperty(prefix, BigDecimal.class, new BigDecimal(fallback)).max(BigDecimal.ZERO);
    }

    private long limit(String field, long defaultValue) {
        return Math.max(0L, env.getProperty("bizagent.governance.budget." + field, Long.class, defaultValue));
    }

    private static long elapsed(Instant start) { return Math.max(0, Duration.between(start, Instant.now()).toMillis()); }
    private static String safe(String value) {
        return value == null ? null : value.matches("[A-Za-z0-9_./:-]{1,85}") && !value.startsWith("sk-") ? value : "REDACTED";
    }

    /** 竞争的超时、取消和成功只允许一个终态结算。未知用量保留预占，不产生精确账单。 */
    private final class Reservation implements Ticket {
        private final long id;
        private final Context context;
        private final Kind kind;
        private final String model;
        private final Instant started;
        private final int reserved;
        private final BigDecimal maximum;
        private final ModelRate rate;
        private final AtomicBoolean done = new AtomicBoolean();

        Reservation(long id, Context context, Kind kind, String model, Instant started, int reserved, BigDecimal maximum,
                    ModelRate rate) {
            this.id = id;
            this.context = context;
            this.kind = kind;
            this.model = model;
            this.started = started;
            this.reserved = reserved;
            this.maximum = maximum;
            this.rate = rate;
        }

        @Override
        public void finish(Tokens tokens, String state, String reason) {
            if (!done.compareAndSet(false, true)) return;
            Integer input = tokens == null ? null : nonnegative(tokens.input());
            Integer output = tokens == null ? null : nonnegative(tokens.output());
            Integer cap = tokens == null ? null : nonnegative(tokens.cached());
            Integer cached = cap == null || input == null || cap > input ? null : cap;
            boolean released = "NOT_SENT".equals(state);
            long charged = released ? 0 : input != null && output != null ? (long) input + output : reserved;
            var estimate = input == null || output == null ? null : rate.estimate(input, output, cached == null ? 0 : cached);
            var chargedCost = released ? BigDecimal.ZERO : estimate == null ? maximum : estimate;
            keep(context, () -> {
                db.lockBudget(context.tenantId());
                db.settle(id, input, output, cached, charged, chargedCost, estimate, elapsed(started), safe(state), safe(reason));
                return null;
            });
            add(context, "MODEL", kind.name() + "/" + model, started, state, reason, null, new Tokens(input, output, cached));
        }

        private Integer nonnegative(Integer value) { return value == null || value < 0 ? null : value; }
    }
}
