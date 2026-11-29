package com.bizagent.execution.service;

import com.bizagent.business.api.command.ReplenishmentOperations;
import com.bizagent.business.api.command.ReplenishmentOperations.Receipt;
import com.bizagent.common.telemetry.AiTelemetry;
import com.bizagent.execution.api.ReplenishmentViews.Action;
import com.bizagent.execution.api.ReplenishmentViews.Citation;
import com.bizagent.execution.api.ReplenishmentViews.Draft;
import com.bizagent.execution.api.ReplenishmentViews.Source;
import com.bizagent.execution.api.ReplenishmentViews.State;
import com.bizagent.execution.mapper.ReplenishmentDraftMapper;
import com.bizagent.execution.mapper.ReplenishmentDraftMapper.Row;
import com.bizagent.iam.api.IamRequestAccess;
import com.bizagent.iam.api.IamSession;
import com.bizagent.iam.service.IamAccessService;
import com.bizagent.knowledge.api.KnowledgeQueries;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static com.bizagent.execution.api.ReplenishmentViews.APPROVE;
import static com.bizagent.execution.api.ReplenishmentViews.READ;
import static com.bizagent.execution.api.ReplenishmentViews.SUBMIT;

/** 人工确认、审批和模拟执行的事务边界。模型和远程知识服务不参与审批写入。 */
@Service
@Profile("local & !demo & !prod & !production")
public class ReplenishmentService {
    private static final Logger LOG = LoggerFactory.getLogger(ReplenishmentService.class);
    private static final Duration VALIDITY = Duration.ofHours(24);
    private final ReplenishmentDraftMapper drafts;
    private final ReplenishmentOperations business;
    private final KnowledgeQueries knowledge;
    private final IamAccessService iam;
    private final JsonMapper json;
    private final AiTelemetry telemetry;
    private final TransactionTemplate transactions;
    private final Set<String> active = ConcurrentHashMap.newKeySet();

    ReplenishmentService(ReplenishmentDraftMapper drafts, ReplenishmentOperations business, KnowledgeQueries knowledge,
                         IamAccessService iam, JsonMapper json, PlatformTransactionManager manager, AiTelemetry telemetry) {
        this.drafts = drafts;
        this.business = business;
        this.knowledge = knowledge;
        this.iam = iam;
        this.json = json;
        this.telemetry = telemetry;
        transactions = new TransactionTemplate(manager);
        transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    /**
     * 把浏览器预期范围与实际会话绑定，后续动作重新核验同一用户和选店。
     * @param access 请求携带的服务器会话复核入口
     * @param tenant 页面预期租户
     * @param shop 页面预期店铺
     * @return 当前执行范围
     * @throws AccessDeniedException 会话、范围或读取权限不符
     */
    public static Scope bind(IamRequestAccess access, long tenant, long shop) {
        var user = access.current();
        user.requireShop(READ, tenant, shop);
        return new Scope(access, user.userId(), tenant, shop);
    }

    /**
     * 核对写操作所选范围。范围错配时只在操作者当前有效店铺记拒绝，不查目标租户的草案。
     * @param access 当前请求对应的服务端会话
     * @param tenant 浏览器预期租户
     * @param shop 浏览器预期店铺
     * @param reference 已通过语法校验的请求编号
     * @return 后续会继续复核的可信范围
     * @throws AccessDeniedException 账号没有对应权限或所选范围已变化
     */
    public Scope bindMutation(IamRequestAccess access, long tenant, long shop, String reference) {
        var actor = access.current();
        try {
            actor.requireShop(READ, tenant, shop);
            return new Scope(access, actor.userId(), tenant, shop);
        } catch (AccessDeniedException denied) {
            if (actor.tenant() != null && actor.shop() != null && actor.shop().tenantId() == actor.tenant().id()) {
                transactions.executeWithoutResult(status -> drafts.audit(actor.tenant().id(), actor.shop().id(),
                        reference, actor.userId(), "DENIED", "当前租户、店铺或执行权限不匹配。"));
            }
            throw denied;
        }
    }

    /**
     * 从可信分析读取冻结参数，复核引用和最新业务事实后建立预览。
     * @param scope 当前发起人的会话范围
     * @param source 由应用读取且确认所有权的已核验分析
     * @return 当前预览或该分析已有的草案
     * @throws ResponseStatusException 业务条件变化或知识服务不可用
     * @throws AccessDeniedException 发起人或引用授权失效
     */
    public Draft preview(Scope scope, Source source) {
        Instant started = Instant.now();
        var actor = scope.check(SUBMIT);
        var prior = drafts.byAnalysis(scope.tenant(), scope.shop(), scope.user(), source.analysisId());
        if (prior != null && prior.state() != State.PREVIEW) return view(scope.check(SUBMIT), prior, true);
        verifyKnowledge(actor, source);
        var result = transactions.execute(status -> {
            scope.check(SUBMIT);
            lockActor(scope, scope.user(), SUBMIT);
            drafts.preview(UUID.randomUUID().toString(), scope.tenant(), scope.shop(), scope.user(), source.analysisId(),
                    source.proposal().skuId(), json.writeValueAsString(source));
            var current = drafts.byAnalysis(scope.tenant(), scope.shop(), scope.user(), source.analysisId());
            var row = drafts.lock(scope.tenant(), scope.shop(), current.id());
            if (row.state() == State.PREVIEW) {
                knowledge.requireReferences(actor, List.of(source.citation().chunkId()));
                verifyProposal(actor, source);
            }
            return view(scope.check(SUBMIT), row, true);
        });
        trace(scope, result.analysisId(), "APPROVAL", "PREVIEW", started, result.state().name(), null);
        return result;
    }

    /**
     * 显式确认预览，首次提交核对当前制度、业务快照和幂等键。
     * @param scope 当前发起人的会话范围
     * @param id 服务端预览编号
     * @param key 此次确认的稳定客户端请求键
     * @return 同一预览的当前草案及状态
     * @throws ResponseStatusException 同标识改绑、参数变化、引用失效或不可见
     */
    public Draft submit(Scope scope, String id, String key) {
        Instant started = Instant.now();
        var actor = scope.check(SUBMIT);
        var initial = find(scope, id);
        if (initial.ownerId() != scope.user()) {
            transactions.executeWithoutResult(status -> audit(scope, id, "DENIED", "预览属于其他发起人。"));
            throw new AccessDeniedException("Access denied");
        }
        if (initial.state() == State.PREVIEW) {
            try {
                verifyKnowledge(actor, source(initial));
            } catch (AccessDeniedException | ResponseStatusException refused) {
                transactions.executeWithoutResult(status -> audit(scope, id, "DENIED", "未取得有效制度证据，保留预览。"));
                throw refused;
            }
        }

        var outcome = transactions.execute(status -> {
            scope.check(SUBMIT);
            var row = locked(scope, id);
            if (row == null || row.ownerId() != scope.user()) return deny(scope, id, HttpStatus.NOT_FOUND, "草案不可见。");
            var current = lockActor(scope, scope.user(), SUBMIT);
            // 首次提交校验完毕后才建立请求绑定。并发重复提交在同一草案行上串行。
            String bound = drafts.submission(scope.tenant(), scope.user(), key);
            if (bound != null && !bound.equals(id)) return deny(scope, id, HttpStatus.CONFLICT, "提交标识已用于另一份预览。");
            if (row.state() == State.PREVIEW) {
                try {
                    var saved = source(row);
                    knowledge.requireReferences(current, List.of(saved.citation().chunkId()));
                    verifyProposal(current, saved);
                } catch (AccessDeniedException invalidReference) {
                    return deny(scope, id, HttpStatus.CONFLICT, "制度引用已失效，请重新分析。");
                } catch (ResponseStatusException invalid) {
                    return deny(scope, id, HttpStatus.CONFLICT, invalid.getReason());
                }
            }
            drafts.bindSubmission(scope.tenant(), scope.user(), key, id, row.state() == State.PREVIEW);
            if (!id.equals(drafts.submission(scope.tenant(), scope.user(), key))) {
                return deny(scope, id, HttpStatus.CONFLICT, "提交标识已用于另一份预览。");
            }
            if (row.state() == State.PREVIEW) {
                changed(drafts.submit(id, row.revision(), Instant.now().plus(VALIDITY)));
                audit(scope, id, "SUBMITTED", null);
            }
            return accepted(find(scope, id));
        });
        var result = view(scope.check(SUBMIT), outcome.require(), true);
        trace(scope, result.analysisId(), "APPROVAL", "SUBMIT", started, result.state().name(), null);
        return result;
    }

    /**
     * 独立主管审核当前版本。批准和审计先提交，之后才领取并进入模拟业务事务。
     * @param scope 审批者当前会话范围
     * @param id 草案编号
     * @param revision 客户端当时看到的状态版本
     * @param approve 通过或驳回
     * @param reason 驳回原因，批准时为空
     * @return 已驳回、失效或执行后读回的最新状态
     * @throws ResponseStatusException 本人审批、过期版本或越权请求
     */
    public Draft decide(Scope scope, String id, int revision, boolean approve, String reason) {
        Instant started = Instant.now();
        scope.check(READ);
        var outcome = transactions.execute(status -> {
            var current = scope.check(READ);
            var row = locked(scope, id);
            if (row == null || !mayRead(current, row)) return deny(scope, id, HttpStatus.NOT_FOUND, "草案不可见。");
            if (row.ownerId() == scope.user() || !current.permissions().contains(APPROVE)) {
                return deny(scope, id, HttpStatus.FORBIDDEN, "审批需要同店的独立主管。");
            }
            if (approve && Objects.equals(row.approvedBy(), scope.user())
                    && Objects.equals(row.approvedVersion(), revision + 1)) return accepted(row);
            if (row.state() != State.PENDING || row.revision() != revision) {
                return deny(scope, id, HttpStatus.CONFLICT, "草案状态或版本已变化。");
            }
            lockActor(scope, scope.user(), APPROVE);
            String invalid = verifyApproval(scope, row);
            if (invalid != null) return accepted(transition(scope, row, State.INVALIDATED, "INVALIDATED", invalid));
            if (!approve) return accepted(transition(scope, row, State.REJECTED, "REJECTED", reason));
            changed(drafts.approve(id, revision, scope.user()));
            audit(scope, id, "APPROVED", null);
            return accepted(find(scope, id));
        });
        var row = outcome.require();
        trace(scope, row.analysisId(), "APPROVAL", "DECIDE", started, row.state().name(), null);
        if (row.state() == State.APPROVED) execute(scope, id, false);
        return detail(scope, id);
    }

    /**
     * 查询当前店铺内本人草案或主管可审批的记录，列表排除未确认预览。
     * @param scope 已绑定的读取范围
     * @return 当前店铺最新的最多 50 份可见草案
     * @throws AccessDeniedException 范围或权限已收回
     */
    public List<Draft> list(Scope scope) {
        var actor = scope.check(READ);
        var rows = drafts.list(scope.tenant(), scope.shop(), scope.user(), actor.permissions().contains(APPROVE));
        var current = scope.check(READ);
        return rows.stream().filter(row -> mayRead(current, row)).map(row -> view(current, row, false)).toList();
    }

    /**
     * 在当前授权下读回草案、原批准版本回执和审计链。
     * @param scope 已绑定的读取范围
     * @param id 草案编号
     * @return 当前用户有权访问的状态、证据和可用动作
     * @throws ResponseStatusException 草案不存在或不可见
     */
    public Draft detail(Scope scope, String id) {
        scope.check(READ);
        var row = find(scope, id);
        var actor = scope.check(READ);
        if (!mayRead(actor, row)) throw missing();
        return view(actor, row, true);
    }

    /**
     * 在原批准版本上查明结果，或在确认无副作用后由独立主管发起唯一一次人工重试。
     * @param scope 恢复操作者的会话范围
     * @param id 原草案编号
     * @param retry 是否明确提交人工重试
     * @return 已核对的原回执、未知或可重试状态
     * @throws ResponseStatusException 未确认无副作用时发起重试或当前不可见
     */
    public Draft recover(Scope scope, String id, boolean retry) {
        Instant started = Instant.now();
        scope.check(APPROVE);
        var first = find(scope, id);
        if (first.ownerId() == scope.user() || !mayRead(scope.check(READ), first)) {
            throw new AccessDeniedException("Access denied");
        }
        if (retry || first.state() == State.APPROVED) {
            execute(scope, id, retry);
        } else if ((first.state() == State.EXECUTING || first.state() == State.VERIFYING) && active.add(id)) {
            try {
                transactions.executeWithoutResult(status -> {
                    lockActor(scope, scope.user(), APPROVE);
                    var row = locked(scope, id);
                    if (row != null && (row.state() == State.EXECUTING || row.state() == State.VERIFYING)) {
                        reconcile(scope, row);
                    }
                });
            } finally {
                active.remove(id);
            }
        }
        var result = detail(scope, id);
        trace(scope, result.analysisId(), "EXECUTION", "RECONCILE", started, result.state().name(), null);
        return result;
    }

    /**
     * 记录已认证请求的字段篡改，不接受任何客户端提供的草案内容。
     * @param scope 审核过的请求范围
     * @param id 请求指向的目标编号
     * @throws AccessDeniedException 当前会话或范围已失效
     */
    public void recordInvalidPayload(Scope scope, String id) {
        scope.check(READ);
        transactions.executeWithoutResult(status -> audit(scope, id, "DENIED", "提交了非白名单参数。"));
    }

    /** 领取、建单与故障核对使用不同事务。未完成原尝试的任务不能获得新领取。 */
    private void execute(Scope scope, String id, boolean retry) {
        if (!active.add(id)) return;
        try {
            var claim = transactions.execute(status -> claim(scope, id, retry));
            var row = claim.require();
            if (row == null || row.state() != State.EXECUTING || row.attemptToken() == null) return;
            Instant started = Instant.now();
            String state = "FAILED";
            try {
                state = transactions.execute(status -> finishClaim(scope, id, row.attemptToken())).name();
            } catch (RuntimeException failure) {
                LOG.warn("模拟补货事务失败 draftId={} type={}", id, failure.getClass().getSimpleName());
                try {
                    // 即使后续核对再次遇到连接故障，也保留有待核对的批准版本，避免贸然重试。
                    transactions.executeWithoutResult(status -> {
                        var saved = locked(scope, id);
                        if (saved != null && row.attemptToken().equals(saved.attemptToken())) {
                            transition(scope, saved, State.VERIFYING, "VERIFYING", "尝试结束，等待核对原批准版本。");
                        }
                    });
                    transactions.executeWithoutResult(status -> {
                        var saved = locked(scope, id);
                        if (saved != null && saved.state() == State.VERIFYING) reconcile(scope, saved);
                    });
                } catch (RuntimeException unavailable) {
                    throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "执行结果暂无法核对，请查询原草案。");
                }
            } finally {
                trace(scope, row.analysisId(), "EXECUTION", "WRITE_TRANSACTION", started, state,
                        "FAILED".equals(state) ? "CHECK_DOMAIN_AUDIT" : null);
            }
        } finally {
            active.remove(id);
        }
    }

    /** 仅使用已批准参数领取。未实际领取时返回当前态并保留原尝试。 */
    private Outcome claim(Scope scope, String id, boolean retry) {
        scope.check(APPROVE);
        var row = locked(scope, id);
        if (row == null || row.ownerId() == scope.user()) return deny(scope, id, HttpStatus.FORBIDDEN, "执行需要独立主管。");
        lockActor(scope, scope.user(), APPROVE);
        if (row.state() == State.EXECUTED) return accepted(row);
        if (retry ? row.state() != State.RETRYABLE || row.attempts() != 1 : row.state() != State.APPROVED) {
            if (retry) return deny(scope, id, HttpStatus.CONFLICT, "尚未确认原执行无副作用，或重试次数已用完。");
            // 已在途的任务只允许原领取执行，不能把旧 token 交给新请求。
            return new Outcome(null, null, null);
        }
        if (expired(row)) return accepted(transition(scope, row, State.INVALIDATED, "INVALIDATED", "草案已过期。"));
        changed(drafts.claim(id, row.revision(), UUID.randomUUID().toString()));
        audit(scope, id, retry ? "RETRIED" : "CLAIMED", null);
        return accepted(find(scope, id));
    }

    /** 写事务内复核领取栅栏、当事人、当前规则和业务参数，再原子建单、记成功和审计。 */
    private State finishClaim(Scope scope, String id, String token) {
        var row = locked(scope, id);
        if (row == null || row.state() != State.EXECUTING || !token.equals(row.attemptToken())) return row == null ? State.VERIFYING : row.state();
        try {
            if (expired(row)) throw new ResponseStatusException(HttpStatus.CONFLICT, "草案已过期。");
            scope.check(APPROVE);
            lockActor(scope, scope.user(), APPROVE);
            lockActor(scope, row.approvedBy(), APPROVE);
            var owner = lockActor(scope, row.ownerId(), SUBMIT);
            business.create(owner, id, row.approvedVersion(), source(row).proposal());
        } catch (AccessDeniedException revoked) {
            transition(scope, row, State.INVALIDATED, "INVALIDATED", "发起、批准或当前执行权限已失效。");
            return State.INVALIDATED;
        } catch (ResponseStatusException changedFacts) {
            if (changedFacts.getStatusCode().value() != 409) throw changedFacts;
            transition(scope, row, State.INVALIDATED, "INVALIDATED", changedFacts.getReason());
            return State.INVALIDATED;
        }
        transition(scope, row, State.EXECUTED, "EXECUTED", null);
        return State.EXECUTED;
    }

    /** 只追加到同租户和店铺的既有分析追踪。审批审计仍由领域事务保存。 */
    private void trace(Scope scope, String analysisId, String stage, String label, Instant started, String state, String reason) {
        telemetry.stage(new AiTelemetry.Context(analysisId, analysisId, scope.tenant(), scope.shop(), null),
                stage, label, started, state, reason);
    }

    /** 只有取得行锁且原尝试已经结束才能确认无单。存在异常回执时保留待核对。 */
    private void reconcile(Scope scope, Row row) {
        var receipt = business.receipt(row.tenantId(), row.shopId(), row.id(), row.approvedVersion());
        if (receipt != null) {
            transition(scope, row, State.EXECUTED, "RECONCILED", "已按原批准版本核对模拟补货单。");
        } else if (expired(row)) {
            transition(scope, row, State.INVALIDATED, "INVALIDATED", "未生成单据，草案已到期。");
        } else {
            transition(scope, row, State.RETRYABLE, "ROLLED_BACK", row.attempts() == 1
                    ? "确认原事务未建单，可以由主管重试一次。" : "确认未建单，授权重试次数已用完。");
        }
    }

    /** 审批前复核发起权限和冻结条件。暂时数据库异常由事务外层处理，保留待审批。 */
    private String verifyApproval(Scope scope, Row row) {
        if (expired(row)) return "草案已过期。";
        try {
            var owner = lockActor(scope, row.ownerId(), SUBMIT);
            verifyProposal(owner, source(row));
            return null;
        } catch (AccessDeniedException revoked) {
            return "发起人的当前授权已失效。";
        } catch (ResponseStatusException invalid) {
            if (invalid.getStatusCode().value() != 409) throw invalid;
            return invalid.getReason();
        }
    }

    /** 核对服务器冻结结果与业务模块锁内复算一致。 */
    private void verifyProposal(IamSession actor, Source source) {
        var proposed = source.proposal();
        if (!proposed.matches(business.assess(actor, proposed.sku(), proposed.policyVersion()))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "证据已变化，请重新分析。");
        }
    }

    /** 检查远程原件和索引，只在预览及首次提交的数据库写事务之前调用。 */
    private void verifyKnowledge(IamSession actor, Source source) {
        knowledge.requirePolicyEvidence(actor, source.citation().chunkId(), source.proposal().policyVersion());
    }

    /** 领域状态、业务审计都写入调用方持有的事务。 */
    private Row transition(Scope scope, Row row, State state, String event, String reason) {
        changed(drafts.transition(row.id(), row.revision(), state, reason));
        audit(scope, row.id(), event, reason);
        return find(scope, row.id());
    }

    /** 撤权后保留草案可见事实和审计，隐藏当前不可见的引用元数据。 */
    private Draft view(IamSession actor, Row row, boolean includeAudit) {
        var saved = source(row);
        Citation cite = saved.citation();
        try {
            knowledge.requireReferences(actor, List.of(cite.chunkId()));
        } catch (AccessDeniedException hidden) {
            cite = null;
        }
        // 进程中断后不会遗留活跃领取者。只提供核对入口，仍以持久化批准版本查单。
        State shown = row.state() == State.EXECUTING && !active.contains(row.id()) ? State.VERIFYING : row.state();
        Receipt receipt = null;
        if (shown == State.EXECUTED || shown == State.VERIFYING) {
            try {
                receipt = business.receipt(row.tenantId(), row.shopId(), row.id(), row.approvedVersion());
            } catch (DataAccessException unavailable) {
                if (shown == State.EXECUTED) throw unavailable;
                LOG.info("原模拟补货回执暂不可核对 draftId={}", row.id());
            }
        }
        return new Draft(row.id(), row.analysisId(), saved.proposal(), cite, shown, row.revision(), row.ownerId(),
                row.approvedBy(), row.approvedVersion(), row.attempts(), row.expiresAt(), row.reason(),
                actions(actor, row), receipt, includeAudit ? drafts.auditTrail(row.tenantId(), row.shopId(), row.id()) : List.of());
    }

    /** 审批动作由真实权限、状态和隔离约束决定。 */
    private List<Action> actions(IamSession actor, Row row) {
        if (actor.userId() == row.ownerId()) {
            return row.state() == State.PREVIEW && actor.permissions().contains(SUBMIT) ? List.of(Action.SUBMIT) : List.of();
        }
        if (!actor.permissions().contains(APPROVE)) return List.of();
        return switch (row.state()) {
            case PENDING -> List.of(Action.APPROVE, Action.REJECT);
            case APPROVED, EXECUTING, VERIFYING -> List.of(Action.RECOVER);
            case RETRYABLE -> row.attempts() == 1 && !expired(row) ? List.of(Action.RETRY) : List.of();
            default -> List.of();
        };
    }

    private Source source(Row row) { return json.readValue(row.frozen(), Source.class); }
    private boolean expired(Row row) { return row.expiresAt() == null || !row.expiresAt().isAfter(Instant.now()); }

    private boolean mayRead(IamSession actor, Row row) {
        return actor.userId() == row.ownerId() || row.state() != State.PREVIEW && actor.permissions().contains(APPROVE);
    }

    private IamSession lockActor(Scope scope, long user, String permission) {
        return iam.lockActionGrant(user, scope.tenant(), scope.shop(), permission);
    }

    private Row find(Scope scope, String id) {
        var row = drafts.find(scope.tenant(), scope.shop(), id);
        if (row == null) throw missing();
        return row;
    }

    private Row locked(Scope scope, String id) { return drafts.lock(scope.tenant(), scope.shop(), id); }
    private ResponseStatusException missing() { return new ResponseStatusException(HttpStatus.NOT_FOUND, "草案不可见。"); }
    private void audit(Scope scope, String id, String event, String note) {
        drafts.audit(scope.tenant(), scope.shop(), id, scope.user(), event, note);
    }

    private Outcome accepted(Row row) { return new Outcome(row, null, null); }
    private Outcome deny(Scope scope, String id, HttpStatus error, String reason) {
        audit(scope, id, "DENIED", reason);
        return new Outcome(null, error, reason);
    }

    private void changed(int rows) {
        if (rows != 1) throw new IllegalStateException("草案状态条件更新失效");
    }

    /** @param access 原会话的实时权限复核
     *  @param user 可信操作者
     *  @param tenant 预期租户
     *  @param shop 预期店铺
     */
    public record Scope(IamRequestAccess access, long user, long tenant, long shop) {
        IamSession check(String permission) {
            var current = access.current();
            if (current.userId() != user) throw new AccessDeniedException("Access denied");
            current.requireShop(READ, tenant, shop);
            current.requireShop(permission, tenant, shop);
            return current;
        }
    }

    /** @param row 已授权的草案或无需执行时为空
     *  @param error 已提交拒绝审计后对外返回的 HTTP 状态
     *  @param reason 拒绝原因
     */
    private record Outcome(Row row, HttpStatus error, String reason) {
        Row require() {
            if (error != null) throw new ResponseStatusException(error, reason);
            return row;
        }
    }
}
