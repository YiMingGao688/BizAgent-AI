package com.bizagent.knowledge.service;

import com.bizagent.common.telemetry.AiTelemetry;
import com.bizagent.iam.api.IamSession;
import com.bizagent.knowledge.mapper.KnowledgeIngestMapper;
import com.bizagent.knowledge.mapper.KnowledgeIngestMapper.Batch;
import com.bizagent.knowledge.mapper.KnowledgeIngestMapper.Event;
import com.bizagent.knowledge.mapper.KnowledgeIngestMapper.Job;
import com.bizagent.knowledge.mapper.KnowledgeMapper;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** 管理入库提交、有限退避和消费租约。MySQL 的提交状态决定消息是否可确认。 */
@Service
@DependsOnDatabaseInitialization
@Profile("local & !demo & !prod & !production")
final class KnowledgeIngestQueue {
    static final String ORIGIN = "INGEST_QUEUE";
    static final String PAID_REVIEW = "EMBEDDING_REVIEW_REQUIRED";
    private static final int MAX_ATTEMPTS = 3;
    private static final int MAX_DELIVERY_REPLAYS = 3;
    private static final Set<String> RETRYABLE = Set.of("OBJECT_READ_FAILED", "VECTOR_UNAVAILABLE", "VECTOR_DELETE_FAILED",
            "VECTOR_WRITE_FAILED", "VECTOR_PARTIAL_WRITE", "EMBEDDING_RATE_LIMITED", "EMBEDDING_TIMEOUT",
            "EMBEDDING_PROVIDER_TRANSIENT", "CONSUMER_INTERRUPTED", "INGEST_TRANSIENT");

    private final KnowledgeIngestMapper db;
    private final KnowledgeMapper knowledge;
    private final AiTelemetry telemetry;
    private final TransactionTemplate tx;
    private final Duration lease;
    private final long retrySeconds;
    private final Duration deliveryGrace;

    KnowledgeIngestQueue(KnowledgeIngestMapper db, KnowledgeMapper knowledge, AiTelemetry telemetry,
                         PlatformTransactionManager manager, Environment config) {
        this.db = db;
        this.knowledge = knowledge;
        this.telemetry = telemetry;
        tx = new TransactionTemplate(manager);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        lease = Duration.ofSeconds(Math.clamp(config.getProperty("bizagent.knowledge.ingest.lease-seconds", Long.class, 45L), 10, 120));
        retrySeconds = Math.clamp(config.getProperty("bizagent.knowledge.ingest.retry-seconds", Long.class, 5L), 1, 60);
        deliveryGrace = Duration.ofSeconds(Math.clamp(config.getProperty("bizagent.knowledge.ingest.delivery-grace-seconds", Long.class, 300L), 60, 3600));
    }

    /** 同事务受理与记录 Outbox。提供核对编号时只解除已结束任务的付费待核对状态，并持久化审计。 */
    Job enqueue(long version, IamSession actor, int authVersion, String providerReference) {
        String trace = id();
        String event = id();
        Instant now = Instant.now();
        if (providerReference != null) {
            var previous = db.lock(version);
            if (previous == null || db.releaseReviewedHold(version) != 1) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "该版本已无需核对，请刷新后重新查看。");
            }
            db.recordPaidReview(trace, previous.traceId(), version, actor.userId(), providerReference, now);
        }
        if (db.enqueue(version, actor.userId(), actor.shop().id(), authVersion, trace, event, now) != 1
                || knowledge.enqueueVersion(version) != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该版本无法重新受理。");
        }
        db.addEvent(event, version, trace, "INGEST", now);
        return db.job(version);
    }

    /** 领用持久化输入。布尔值表示已安全忽略旧事件，空领取且 false 需保留消息。 */
    Claim claim(String eventId) {
        return tx.execute(status -> {
            var event = db.event(eventId);
            if (event == null || !"INGEST".equals(event.kind()) || "DONE".equals(event.state())) return Claim.ACK;
            var job = db.lock(event.versionId());
            if (job == null || !event.id().equals(job.dispatchId()) || !"PROCESSING".equals(job.versionStatus())
                    || job.deletedAt() != null) {
                db.consumed(event.id());
                return Claim.ACK;
            }
            Instant now = Instant.now();
            if (event.availableAt().isAfter(now) || job.runToken() != null) return Claim.WAIT;
            if (db.claim(job.versionId(), event.id(), id(), now.plus(lease)) != 1) return Claim.WAIT;
            return new Claim(db.job(job.versionId()), false);
        });
    }

    /** 阶段推进和付费占位都要求原栅栏有效。失败抛出时调用方不进行外部操作。 */
    void checkpoint(Job job, String phase, Boolean paid) {
        if (db.checkpoint(job.versionId(), job.runToken(), phase, Instant.now().plus(lease), paid) != 1) {
            throw new StaleIngest();
        }
    }

    /** 当前版本已核验完成的批次可跳过供应商调用，重新写入向量索引。 */
    Batch batch(Job job, int offset) {
        return db.batch(job.versionId(), offset);
    }

    /** 保存已返回的向量及解除该批待核对标记须一起提交，崩溃后只恢复已有明确结果的批次。 */
    void saveBatch(Job job, int offset, Batch batch) {
        tx.executeWithoutResult(status -> {
            checkpoint(job, "INDEXING", false);
            db.saveBatch(job.versionId(), offset, batch);
        });
    }

    /** 发布成功或原文彻底清理后移除暂存向量。 */
    void discardBatches(long version) {
        db.discardBatches(version);
    }

    /** 在版本激活的同一个事务里完成消费。Broker 的 ACK 在事务提交后发送。 */
    void finish(Job job) {
        if (db.finish(job.versionId(), job.runToken()) != 1) throw new StaleIngest();
        db.consumed(job.dispatchId());
        discardBatches(job.versionId());
    }

    /**
     * 将失败变为已持久化的下一次受理或终态。已丢失栅栏的工作者不再处理消息。
     * 返回值为 false 时没有可靠确认依据，保留 Broker 重投。
     */
    boolean failure(Job running, String reason) {
        var outcome = tx.execute(status -> {
            var job = db.lock(running.versionId());
            if (job == null || !Objects.equals(running.runToken(), job.runToken()) || !"PROCESSING".equals(job.versionStatus())) return null;
            return resolveFailure(job, reason);
        });
        recordOutcome(outcome);
        return outcome != null;
    }

    /** 只恢复确实过期的领取；未领取但已经发送太久的消息通过同一事件号补发。 */
    void recover() {
        Instant now = Instant.now();
        db.expireUploads(now.minusSeconds(120));
        for (var expired : db.expired()) {
            var outcome = tx.execute(status -> {
                var job = db.lock(expired.versionId());
                if (job == null || !Objects.equals(job.runToken(), expired.runToken()) || job.leaseUntil() == null
                        || job.leaseUntil().isAfter(Instant.now())) return null;
                return resolveFailure(job, "CONSUMER_INTERRUPTED");
            });
            recordOutcome(outcome);
        }
        for (var overdue : db.overdue(now.minus(deliveryGrace))) {
            var outcome = tx.execute(status -> {
                var job = db.lock(overdue.versionId());
                if (job == null || !overdue.id().equals(job.dispatchId()) || job.runToken() != null
                        || !"PROCESSING".equals(job.versionStatus())) return null;
                var event = db.event(overdue.id());
                if (!"SENT".equals(event.state()) || event.sentAt().isAfter(now.minus(deliveryGrace))) return null;
                if (event.replays() >= MAX_DELIVERY_REPLAYS) return resolveFailure(job, "DELIVERY_TIMEOUT");
                db.replay(event.id(), event.replays());
                return new Outcome(job, "RETRY", "DELIVERY_UNCONFIRMED", now);
            });
            recordOutcome(outcome);
        }
    }

    /** 业务重试和 Broker 的未确认重投分开。付费标记存在时转人工核对。 */
    private Outcome resolveFailure(Job job, String reason) {
        String safe = job.paidHold() ? PAID_REVIEW : reason;
        var at = Instant.now();
        db.consumed(job.dispatchId());
        if (job.deletedAt() == null && job.cycleAttempts() < MAX_ATTEMPTS && RETRYABLE.contains(safe)) {
            String next = id();
            db.waitRetry(job.versionId(), next, safe);
            db.addEvent(next, job.versionId(), job.traceId(), "INGEST",
                    at.plusSeconds(retrySeconds * (1L << Math.max(0, job.cycleAttempts() - 1))));
            return new Outcome(job, "RETRY", safe, at);
        }
        knowledge.failVersion(job.versionId());
        db.fail(job.versionId(), safe);
        db.addEvent(id(), job.versionId(), job.traceId(), "DEAD", at);
        return new Outcome(job, "FAILED", safe, at);
    }

    /** 消费进入已提交终态后记录状态。追踪写失败不会撤销任务事务。 */
    private void recordOutcome(Outcome outcome) {
        if (outcome == null) return;
        var context = trace(outcome.job());
        telemetry.begin(context, ORIGIN, outcome.job().acceptedAt());
        String phase = "RETRY".equals(outcome.state()) ? "INGEST_RETRY" : "INGEST_FAILED";
        telemetry.stage(context, phase, null, outcome.at(), outcome.state(), outcome.reason());
        if ("FAILED".equals(outcome.state())) telemetry.complete(context, "FAILED", outcome.job().acceptedAt());
    }

    List<Event> pending() { return db.pending(); }

    void sent(Event event) { db.sent(event.id()); }

    void defer(Event event) {
        int backoff = Math.min(30, 1 << Math.min(5, event.sendAttempts()));
        db.sendLater(event.id(), Instant.now().plusSeconds(backoff));
    }

    /** 旧版本的死信只转发编号，避免与同一文档的另一次人工受理错误关联。 */
    Job owner(Event event) {
        var job = db.job(event.versionId());
        return job != null && event.traceId().equals(job.traceId()) ? job : null;
    }

    boolean requiresPaidReview(long version) {
        var job = db.job(version);
        return job != null && job.paidHold();
    }

    static AiTelemetry.Context trace(Job job) {
        return new AiTelemetry.Context(job.traceId(), job.traceId(), job.tenantId(), job.requestShopId(), null);
    }

    private static String id() { return UUID.randomUUID().toString(); }

    /** @param job 领取成功且从数据库重新读出的任务
     *  @param acknowledge 事件不存在、已过期或已经提交状态，可无需执行业务确认
     */
    record Claim(Job job, boolean acknowledge) {
        static final Claim ACK = new Claim(null, true);
        static final Claim WAIT = new Claim(null, false);
    }
    private record Outcome(Job job, String state, String reason, Instant at) {}

    /** 表示另一个领取或恢复已经接手，原消费者不再发布或写失败状态。 */
    static final class StaleIngest extends RuntimeException {}
}
