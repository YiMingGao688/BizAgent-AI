package com.bizagent.agent.service;

import com.bizagent.agent.dto.ConversationViews.Event;
import com.bizagent.agent.dto.ConversationViews.TaskStatus;
import com.bizagent.agent.service.AgentConversationStore.Scope;
import com.bizagent.agent.service.AgentConversationStore.Snapshot;
import com.bizagent.common.telemetry.AiTelemetry;
import com.bizagent.common.telemetry.AiTraceScope;
import jakarta.annotation.PreDestroy;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/** 每条连接按序观察已持久化的任务快照，与运行任务分离。 */
@Service
@Profile("local & !demo & !prod & !production")
public class AgentTaskStream {
    private final AgentConversationStore store;
    private final AiTelemetry telemetry;
    private final Semaphore subscribers = new Semaphore(24);
    private final java.util.concurrent.ExecutorService connections = Executors.newVirtualThreadPerTaskExecutor();

    AgentTaskStream(AgentConversationStore store, AiTelemetry telemetry) {
        this.store = store;
        this.telemetry = telemetry;
    }

    @PreDestroy
    void shutdown() {
        connections.shutdownNow();
    }

    /**
     * 从指定序号后订阅当前授权任务。断流或多次订阅均不会再次执行分析。
     *
     * @param scope 连接建立时的可信主体、范围和后续 IAM 复核入口
     * @param id 已受理的任务标识
     * @param after 客户端已经消费的最后一个事件序号
     * @param responseStarted MVC 已提交响应头与初始注释的检查
     * @return 同源 MVC 事件流，终态或撤权后关闭
     * @throws ResponseStatusException 任务不可见或并发连接数已经达到上限
     * @throws AccessDeniedException 无权订阅当前任务
     */
    public SseEmitter subscribe(Scope scope, String id, int after, BooleanSupplier responseStarted) {
        var initial = store.load(scope, id);
        if (after > initial.task().sequence()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "事件序号超过任务已提交的进度。");
        }
        if (!subscribers.tryAcquire()) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "分析连接繁忙，请稍后重连。");
        }
        var emitter = new SseEmitter(60_000L);
        var detached = new AtomicBoolean();
        emitter.onCompletion(() -> detached.set(true));
        emitter.onTimeout(() -> detached.set(true));
        emitter.onError(error -> detached.set(true));
        try {
            connections.execute(() -> tail(scope, initial, after, emitter, detached, responseStarted));
            return emitter;
        } catch (RejectedExecutionException shuttingDown) {
            subscribers.release();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "分析订阅暂时不可用。");
        }
    }

    /** 交付前核验每个分片，空闲时复核当前授权并用注释心跳发现连接断开。 */
    private void tail(Scope scope, Snapshot snapshot, int cursor, SseEmitter emitter, AtomicBoolean detached,
                      BooleanSupplier responseStarted) {
        long lastCheck = System.nanoTime();
        long lastWrite = lastCheck;
        String id = snapshot.task().id();
        var trace = new AiTelemetry.Context(id, snapshot.task().conversationId(), scope.initial().tenant().id(),
                scope.initial().shop().id(), null);
        Instant started = Instant.now();
        String state = "DISCONNECTED";
        try (var binding = AiTraceScope.bind(trace)) {
            // MVC 初始化前只允许缓冲注释。业务事件等响应真正开始后才检查授权并写出。
            emitter.send(SseEmitter.event().comment("connected"));
            while (!responseStarted.getAsBoolean() && !detached.get()) {
                if (System.nanoTime() - lastCheck >= 5_000_000_000L) {
                    emitter.complete();
                    return;
                }
                Thread.sleep(10);
            }
            while (!detached.get()) {
                if (snapshot.task().sequence() > cursor) {
                    var events = events(snapshot);
                    while (!detached.get() && cursor < events.size()) {
                        var event = events.get(cursor);
                        var message = SseEmitter.event().id(Integer.toString(cursor + 1))
                                .name(event.name()).data(event.payload(), MediaType.APPLICATION_JSON);
                        store.deliver(scope, snapshot, () -> writeEvent(emitter, message));
                        cursor++;
                        lastCheck = lastWrite = System.nanoTime();
                    }
                }
                if (snapshot.task().status().terminal()) {
                    state = "OK";
                    break;
                }
                long now = System.nanoTime();
                if (now - lastCheck >= 1_000_000_000L) {
                    store.requireDelivery(scope, snapshot);
                    lastCheck = now;
                }
                if (now - lastWrite >= 5_000_000_000L) {
                    store.requireDelivery(scope, snapshot);
                    emitter.send(SseEmitter.event().comment("heartbeat"));
                    lastWrite = now;
                }
                Thread.sleep(200);
                snapshot = store.poll(scope, id);
            }
            emitter.complete();
        } catch (AccessDeniedException revoked) {
            state = "DENIED";
            // 已传输内容无法撤回。排队数据丢弃，只发送无业务字段的关闭通知。
            signalAccessChange(emitter, detached);
        } catch (IOException | UncheckedIOException disconnected) {
            // 容器负责关闭写入失败的连接。后台任务继续运行。
        } catch (InterruptedException stopped) {
            state = "CANCELLED";
            Thread.currentThread().interrupt();
            emitter.complete();
        } catch (RuntimeException closed) {
            state = "FAILED";
            emitter.complete();
        } finally {
            telemetry.stage(trace, "SSE_DELIVERY", "SUBSCRIBE", started, state, null);
            subscribers.release();
        }
    }

    /** 将单事件出口的连接错误交还订阅循环处理，授权事务随之释放行锁。 */
    private void writeEvent(SseEmitter emitter, SseEmitter.SseEventBuilder message) {
        try {
            emitter.send(message);
        } catch (IOException disconnected) {
            throw new UncheckedIOException(disconnected);
        }
    }

    /** 使用固定撤权通知结束前端重连，避免携带原任务或工具内容。 */
    private void signalAccessChange(SseEmitter emitter, AtomicBoolean detached) {
        try {
            if (!detached.get()) {
                emitter.send(SseEmitter.event().name("access_changed").data("{\"code\":\"DENIED\"}",
                        MediaType.APPLICATION_JSON));
            }
            emitter.complete();
        } catch (IOException | IllegalStateException disconnected) {
            // 浏览器已离开，保持分析任务与订阅生命周期独立。
        }
    }

    /** 事件顺序由稳定的受理、领取、工具日志及终态字段推导，重启后仍可重放。 */
    private List<Emission> events(Snapshot snapshot) {
        var task = snapshot.task();
        var state = new Event(task.id(), null, null, null);
        var result = new ArrayList<Emission>();
        result.add(new Emission("accepted", state));
        if (snapshot.started()) result.add(new Emission("running", state));
        for (var step : task.steps()) {
            result.add(new Emission(step.completed() ? "tool_completed" : "tool_started",
                    new Event(task.id(), step, null, null)));
        }
        if (task.result() != null) {
            result.add(new Emission("result", new Event(task.id(), null, task.result(), null)));
        }
        if (task.status().terminal()) {
            String name = task.status() == TaskStatus.SUCCEEDED ? "completed"
                    : task.status().name().toLowerCase(java.util.Locale.ROOT);
            result.add(new Emission(name, new Event(task.id(), null, null, task.error())));
        }
        return result;
    }

    private record Emission(String name, Event payload) {}
}
