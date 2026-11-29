package com.bizagent.knowledge.service;

import com.bizagent.common.telemetry.AiTelemetry;
import com.bizagent.common.telemetry.AiTraceScope;
import com.bizagent.knowledge.mapper.KnowledgeIngestMapper.Event;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.apache.rocketmq.client.apis.ClientException;
import org.apache.rocketmq.shaded.io.grpc.StatusRuntimeException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** 同一单体内运行有界中继和一个有界消费者。进程退出后任务仍由 MySQL 负责。 */
@Component
@DependsOnDatabaseInitialization
@Profile("local & !demo & !prod & !production")
final class KnowledgeIngestWorker {
    private static final Logger LOG = LoggerFactory.getLogger(KnowledgeIngestWorker.class);
    private final KnowledgeIngestQueue queue;
    private final KnowledgeService knowledge;
    private final AiTelemetry telemetry;
    private final KnowledgeRocketMq rocket;
    private final boolean consume;
    private final ScheduledExecutorService relay = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("bizagent-ingest-relay").factory());
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("bizagent-ingest-consumer").factory());
    private long nextRecovery;
    private long nextSend;
    private long nextReceive;
    private int sendFailures;
    private int receiveFailures;

    KnowledgeIngestWorker(KnowledgeIngestQueue queue, KnowledgeService knowledge, AiTelemetry telemetry, Environment env) {
        this.queue = queue;
        this.knowledge = knowledge;
        this.telemetry = telemetry;
        consume = env.getProperty("bizagent.knowledge.ingest.consume", Boolean.class, true);
        String transport = env.getProperty("bizagent.knowledge.ingest.transport", "database");
        rocket = switch (transport) {
            case "database" -> null;
            case "rocketmq" -> new KnowledgeRocketMq(env.getProperty("bizagent.knowledge.ingest.endpoint", "127.0.0.1:28081"));
            default -> throw new IllegalArgumentException("Unknown knowledge ingestion transport");
        };
    }

    @PostConstruct
    void start() {
        relay.scheduleWithFixedDelay(this::relay, 0, 400, TimeUnit.MILLISECONDS);
        if (rocket != null && consume) worker.scheduleWithFixedDelay(this::poll, 0, 100, TimeUnit.MILLISECONDS);
        LOG.info("knowledge ingestion transport={} consumer={} maxConcurrent=1", rocket == null ? "database" : "rocketmq", consume);
    }

    @PreDestroy
    void shutdown() {
        worker.shutdownNow();
        relay.shutdownNow();
        try {
            worker.awaitTermination(4, TimeUnit.SECONDS);
            relay.awaitTermination(4, TimeUnit.SECONDS);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
        if (rocket != null) rocket.close();
    }

    /** 固定小批量中继，Broker 离线时全局冷却，待发记录留在 MySQL。 */
    private void relay() {
        try {
            long now = System.nanoTime();
            if (now >= nextRecovery) {
                nextRecovery = now + TimeUnit.SECONDS.toNanos(2);
                queue.recover();
            }
            if (now < nextSend || rocket == null && !consume) return;
            for (var event : queue.pending()) {
                if (rocket == null) {
                    // 离线开发沿用同一状态机。选了 RocketMQ 后，故障不会转到此路径。
                    if (event.kind().equals("DEAD") || deliver(event.id())) queue.sent(event);
                } else if (!send(event)) {
                    break;
                }
            }
        } catch (RuntimeException failed) {
            nextSend = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            LOG.warn("knowledge outbox step postponed type={}", failed.getClass().getSimpleName());
        }
    }

    /** 只有获得 Broker 成功响应才标记已发送。未知结果重投同一编号。 */
    private boolean send(Event event) {
        var job = queue.owner(event);
        var trace = job == null ? null : KnowledgeIngestQueue.trace(job);
        Instant started = Instant.now();
        if (job != null) telemetry.begin(trace, KnowledgeIngestQueue.ORIGIN, job.acceptedAt());
        try (var context = AiTraceScope.bind(trace)) {
            rocket.send(event.id(), "DEAD".equals(event.kind()));
        } catch (ClientException | IllegalStateException | StatusRuntimeException failed) {
            // SDK 启动拉路由和既有连接掉线都可能抛非受检异常，同样写入持久退避。
            queue.defer(event);
            nextSend = pause(++sendFailures);
            telemetry.stage(trace, "MQ_SEND", event.kind(), started, "RETRY", "MQ_SEND_FAILED");
            LOG.info("knowledge outbox send delayed type={}", failed.getClass().getSimpleName());
            return false;
        }
        queue.sent(event);
        sendFailures = 0;
        telemetry.stage(trace, "MQ_SEND", event.kind(), started, "OK", null);
        return true;
    }

    /** SDK 不处理领域重试。应用未能可靠落盘的消息保持未确认，交给 Broker 重投。 */
    private void poll() {
        if (System.nanoTime() < nextReceive) return;
        try {
            var messages = rocket.receive();
            receiveFailures = 0;
            for (var message : messages) {
                String id = KnowledgeRocketMq.eventId(message);
                if (id == null || deliver(id)) rocket.ack(message);
            }
        } catch (ClientException | RuntimeException failed) {
            nextReceive = pause(++receiveFailures);
            LOG.info("knowledge consumer waiting type={}", failed.getClass().getSimpleName());
        }
    }

    /** 只对 MySQL 已接受的任务进行一次入库，旧消息直接按持久状态确认。 */
    private boolean deliver(String id) {
        Instant received = Instant.now();
        var claim = queue.claim(id);
        if (claim.job() == null) {
            if (claim.acknowledge()) LOG.info("knowledge event already safe eventId={}", id);
            return claim.acknowledge();
        }
        var job = claim.job();
        var trace = KnowledgeIngestQueue.trace(job);
        telemetry.begin(trace, KnowledgeIngestQueue.ORIGIN, job.acceptedAt());
        telemetry.stage(trace, "MQ_CONSUME", rocket == null ? "DATABASE" : "ROCKETMQ", received, "OK", null);
        return knowledge.ingest(job);
    }

    private long pause(int count) {
        return System.nanoTime() + TimeUnit.SECONDS.toNanos(Math.min(30, 1 << Math.min(5, count - 1)));
    }
}
