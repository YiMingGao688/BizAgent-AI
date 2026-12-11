package com.bizagent.agent.governance;

import com.bizagent.agent.config.AssistantModels;
import com.bizagent.agent.config.AssistantModels.Entry;
import com.bizagent.agent.dto.AgentAnswer.ModelState;
import com.bizagent.agent.dto.ConversationViews.TurnContext;
import com.bizagent.agent.mapper.GovernanceMapper;
import com.bizagent.common.error.InvalidRequestException;
import com.bizagent.common.telemetry.AiTelemetry.Context;
import com.bizagent.iam.api.IamSession;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/** 能力及可用性先筛选，AUTO 再按可复算的结构信号排序。 */
@Service
@Profile("local & !demo & !prod & !production")
public final class ModelRouter {
    public static final String MANAGE = "governance:manage";
    public static final String SELECT = "governance:select";
    public static final int MAX_OUTPUT = 1024;
    private final AssistantModels models;
    private final GovernanceMapper db;
    private final ModelJournal journal;
    private final ConcurrentHashMap<String, Long> cooldown = new ConcurrentHashMap<>();

    ModelRouter(AssistantModels models, GovernanceMapper db, ModelJournal journal) {
        this.models = models;
        this.db = db;
        this.journal = journal;
    }

    public enum Mode { FIXED, AUTO, MANUAL }

    /** @param mode 租户当前生效模式
     *  @param modelKey 固定或默认目录键
     *  @param autoExperimental 自动模式的发布标记
     */
    public record Policy(Mode mode, String modelKey, boolean autoExperimental) {}
    /** @param key 候选的安全目录键
     *  @param eligible 是否通过此轮约束
     *  @param reason 路由拒绝或可用的固定原因
     */
    public record Candidate(String key, boolean eligible, String reason) {}
    /** @param mode 本轮路由模式
     *  @param complexity 固定结构信号得出的复杂度
     *  @param inputBound 首次推理预算估算
     *  @param candidates 所有候选及原因
     *  @param selected 选中目录键
     *  @param fallback 可用于本轮的一个备选
     */
    public record Explanation(Mode mode, int complexity, int inputBound, List<Candidate> candidates, String selected, String fallback) {}
    /** SDK 绑定仅留在应用内。 */
    public record Plan(Entry primary, Entry fallback, Explanation explanation, boolean blockedByBudget) {}
    /** 管理端及已授权手动选择的安全摘要。 */
    public record ModelOption(String key, String name, String provider, boolean simulated, boolean available) {}

    /**
     * 读取当前租户策略，缺省绑定部署的固定模型。
     * @param tenant 可信租户
     * @return 生效策略
     */
    public Policy policy(long tenant) {
        var item = db.policy(tenant);
        return item == null ? new Policy(Mode.FIXED, models.preferred(), false)
                : new Policy(Mode.valueOf(item.mode()), item.modelKey(), "AUTO".equals(item.mode()));
    }

    /**
     * 由管理员配置租户策略。目录中未启用的模型不作为新的首选。
     * @param actor 已校验的当前身份
     * @param mode 请求路由模式
     * @param key 以服务端目录键选择模型
     * @return 更新后的策略
     * @throws AccessDeniedException 当前管理权限失效
     * @throws InvalidRequestException 模式或候选不可用
     */
    public Policy update(IamSession actor, Mode mode, String key) {
        var shop = actor.requireShop(MANAGE, null, null);
        if (mode == null || eligibility(models.entry(key), true, 2048) != null) {
            throw new InvalidRequestException("请选择当前启用且支持经营问答的模型。");
        }
        db.policySet(shop.tenantId(), mode.name(), key);
        return policy(shop.tenantId());
    }

    /**
     * 以当前授权验证用户手动选择，普通手动替换不能绕过租户策略。
     * @param actor 当前经营账号
     * @param key 本轮可选的模型目录键
     * @return 已验证的键或缺省值
     * @throws AccessDeniedException 用户无模型选择权限
     * @throws InvalidRequestException 当前未处于 MANUAL 模式或候选不兼容
     */
    public String manual(IamSession actor, String key) {
        if (key == null) return null;
        actor.requirePermission(SELECT);
        if (policy(actor.tenant().id()).mode() != Mode.MANUAL || eligibility(models.entry(key), true, 2048) != null) {
            throw new InvalidRequestException("当前策略或所选模型不支持本次手动选择。");
        }
        return key;
    }

    /**
     * 返回提交前的首选显示，用量仅在实际调用时计入。
     * @param tenant 可信租户
     * @return 当前首选或可用候选，全部不兼容时不可用
     */
    public ModelState status(long tenant) {
        var policy = policy(tenant);
        var entry = models.entry(policy.modelKey());
        if (eligibility(entry, true, 2048) == null) return entry.state();
        var alternate = fallback(entry, true, 2048);
        if (alternate != null) return alternate.state();
        if (policy.mode() == Mode.AUTO) {
            return models.entries().stream().filter(candidate -> candidate.spec().routeApproved())
                    .filter(candidate -> eligibility(candidate, true, 2048) == null)
                    .map(Entry::state).findFirst().orElse(new ModelState("UNAVAILABLE", null));
        }
        return new ModelState("UNAVAILABLE", null);
    }

    /**
     * 在 Harness 创建前产生一次可审计路由。
     * @param context 本轮可信任务标识及经核准的手动设置
     * @param requiresTools 是否需要 SDK 函数协议
     * @param question 本轮用户输入
     * @param memory 已通过权限复核的会话指代和有界历史，用于估计上下文开销
     * @return 首选和单一已配置备选
     */
    public Plan pick(Context context, boolean requiresTools, String question, TurnContext memory) {
        Instant started = Instant.now();
        var policy = policy(context.tenantId());
        String requested = policy.mode() == Mode.MANUAL && context.manualModel() != null ? context.manualModel() : policy.modelKey();
        int load = question.getBytes(StandardCharsets.UTF_8).length;
        boolean prior = memory.focus() != null;
        int complexity = prior || load > 420 ? 2 : 1;
        int historyBytes = memory.history().turns().stream().mapToInt(previous ->
                previous.question().getBytes(StandardCharsets.UTF_8).length
                        + previous.summary().getBytes(StandardCharsets.UTF_8).length).sum();
        int bound = 7_000 + load + historyBytes + (prior ? 2_000 : 0);
        var candidates = new ArrayList<Candidate>();
        var eligible = new ArrayList<Entry>();
        for (var entry : models.entries()) {
            String reason = eligibility(entry, requiresTools, bound);
            if (reason == null && policy.mode() == Mode.AUTO && !entry.spec().routeApproved()) reason = "AWAITING_VERIFICATION";
            if (reason == null && !journal.affordable(context, entry.spec(), bound)) reason = "BUDGET_EXCEEDED";
            candidates.add(new Candidate(entry.spec().key(), reason == null, reason == null ? "ELIGIBLE" : reason));
            if (reason == null) eligible.add(entry);
        }
        Entry selected = policy.mode() == Mode.AUTO ? eligible.stream()
                .min(Comparator.comparingInt((Entry e) -> Math.max(0, complexity - e.spec().capacity()))
                        .thenComparingInt(e -> e.spec().priority()).thenComparing(e -> e.spec().key())).orElse(null)
                : eligible.stream().filter(entry -> entry.spec().key().equals(requested)).findFirst().orElse(null);
        Entry fallback = fallback(selected == null ? models.entry(requested) : selected, requiresTools, bound);
        if (fallback != null && !eligible.contains(fallback)) fallback = null;
        String reason = switch (policy.mode()) {
            case AUTO -> "AUTO_STRUCTURAL_EXPERIMENT";
            case FIXED -> "FIXED_POLICY";
            case MANUAL -> context.manualModel() == null ? "MANUAL_DEFAULT" : "MANUAL_SELECTION";
        };
        if (selected == null && fallback != null) {
            selected = fallback;
            fallback = null;
            String primary = candidates.stream().filter(item -> item.key().equals(requested)).map(Candidate::reason)
                    .findFirst().orElse("UNKNOWN_MODEL");
            reason = "PRIMARY_" + primary;
            journal.stage(context, "FALLBACK", selected.spec().key(), started, "OK", reason);
        }
        boolean budget = candidates.stream().filter(item -> policy.mode() == Mode.AUTO || item.key().equals(requested))
                .anyMatch(item -> "BUDGET_EXCEEDED".equals(item.reason()));
        if (selected == null) reason = budget ? "BUDGET_EXCEEDED" : "NO_COMPATIBLE_MODEL";
        var explanation = new Explanation(policy.mode(), complexity, bound, List.copyOf(candidates),
                selected == null ? null : selected.spec().key(), fallback == null ? null : fallback.spec().key());
        journal.route(context, started, explanation.selected(), reason, explanation);
        return new Plan(selected, fallback, explanation, budget);
    }

    /**
     * 手动选择只显示本租户生效策略及满足最低能力的模型。
     * @param actor 已授权经营身份
     * @return 当前实际允许选择的列表
     */
    public List<ModelOption> manualOptions(IamSession actor) {
        if (!actor.permissions().contains(SELECT) || policy(actor.tenant().id()).mode() != Mode.MANUAL) return List.of();
        return models.entries().stream().filter(entry -> eligibility(entry, true, 2048) == null)
                .map(entry -> new ModelOption(entry.spec().key(), entry.spec().modelId(), entry.spec().provider(),
                        entry.spec().simulated(), true)).toList();
    }

    /**
     * 暂时隔离上游故障，避免下一个任务立刻继续撞限流。
     * @param model 已注册的目录键
     * @param throttled 是否为明确限流
     */
    public void cool(String model, boolean throttled) {
        cooldown.put(model, System.nanoTime() + TimeUnit.SECONDS.toNanos(throttled ? 45 : 8));
    }

    private Entry fallback(Entry first, boolean tools, int input) {
        if (first == null || first.spec().fallback().equals(first.spec().key())) return null;
        var entry = models.entry(first.spec().fallback());
        return eligibility(entry, tools, input) == null && entry.spec().routeApproved()
                && entry.spec().simulated() == first.spec().simulated() ? entry : null;
    }

    private String eligibility(Entry entry, boolean tools, int input) {
        if (entry == null || !entry.ready()) return "NOT_CONFIGURED_OR_REQUEST_LIMIT";
        var spec = entry.spec();
        if (!spec.capability().structured() || tools && !spec.capability().tools()) return "REQUIRED_CAPABILITY";
        if (input + MAX_OUTPUT > spec.contextTokens()) return "CONTEXT_LIMIT";
        var until = cooldown.get(spec.key());
        return until != null && System.nanoTime() < until ? "PROVIDER_COOLDOWN" : null;
    }
}
