package com.bizagent.agent.service;

import com.bizagent.agent.dto.ConversationViews.Event;
import com.bizagent.agent.dto.ConversationViews.TaskStatus;
import com.bizagent.agent.service.AgentConversationStore.Scope;
import com.bizagent.agent.service.AgentConversationStore.Snapshot;
import com.bizagent.common.telemetry.AiTelemetry;
import com.bizagent.common.telemetry.AiTraceScope;
import jakarta.annotation.PreDestroy;
import jakarta.servlet.AsyncContext;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;

/** 每条连接按序观察已持久化的任务快照，与运行任务分离。 */
@Service
@Profile("local & !demo & !prod & !production")
public class AgentTaskStream {
    private static final byte[] CONNECTED = bytes(":connected\n\n");
    private static final byte[] HEARTBEAT = bytes(":heartbeat\n\n");
    private static final byte[] ACCESS_CHANGED = bytes("event:access_changed\ndata:{\"code\":\"DENIED\"}\n\n");
    private final AgentConversationStore store;
    private final AiTelemetry telemetry;
    private final JsonMapper json;
    private final Semaphore subscribers = new Semaphore(24);
    private final java.util.concurrent.ExecutorService connections = Executors.newVirtualThreadPerTaskExecutor();

    AgentTaskStream(AgentConversationStore store, AiTelemetry telemetry, JsonMapper json) {
        this.store = store;
        this.telemetry = telemetry;
        this.json = json;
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
     * @param request 用于启动同源 Servlet 异步订阅的请求
     * @param response 保留过滤器包装的非阻塞响应出口，终态或撤权后关闭
     * @throws ResponseStatusException 任务不可见或并发连接数已经达到上限
     * @throws AccessDeniedException 无权订阅当前任务
     * @throws IOException 无法打开 Servlet 输出流
     */
    public void subscribe(Scope scope, String id, int after, HttpServletRequest request,
                          HttpServletResponse response) throws IOException {
        var initial = store.load(scope, id);
        if (after > initial.task().sequence()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "事件序号超过任务已提交的进度。");
        }
        if (!subscribers.tryAcquire()) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "分析连接繁忙，请稍后重连。");
        }
        AsyncContext async = null;
        try {
            response.setContentType(MediaType.TEXT_EVENT_STREAM_VALUE);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.setHeader("Cache-Control", "no-store");
            response.setHeader("X-Accel-Buffering", "no");
            response.setHeader("X-BizAgent-Trace-Id", id);
            var output = response.getOutputStream();
            async = request.startAsync(request, response);
            async.setTimeout(60_000L);
            var outlet = new Outlet(async, output);
            async.addListener(outlet);
            output.setWriteListener(outlet);
            connections.execute(() -> tail(scope, initial, after, outlet));
        } catch (RejectedExecutionException shuttingDown) {
            subscribers.release();
            response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
            if (async != null) complete(async);
        } catch (IOException | RuntimeException failure) {
            subscribers.release();
            if (async != null) complete(async);
            throw failure;
        }
    }

    /** 交付前核验每个分片，空闲时复核当前授权并用注释心跳发现连接断开。 */
    private void tail(Scope scope, Snapshot snapshot, int cursor, Outlet outlet) {
        long lastCheck = System.nanoTime();
        long lastWrite = lastCheck;
        String id = snapshot.task().id();
        var trace = new AiTelemetry.Context(id, snapshot.task().conversationId(), scope.initial().tenant().id(),
                scope.initial().shop().id(), null);
        Instant started = Instant.now();
        String state = "DISCONNECTED";
        boolean connected = false;
        try (var binding = AiTraceScope.bind(trace)) {
            while (!outlet.detached) {
                if (!connected && outlet.tryWrite(CONNECTED)) {
                    outlet.flush();
                    connected = true;
                    lastWrite = System.nanoTime();
                }
                if (connected && snapshot.task().sequence() > cursor && outlet.ready()) {
                    var events = events(snapshot);
                    while (cursor < events.size() && outlet.ready()) {
                        var event = events.get(cursor);
                        // 序列化和刷新在锁外。整帧进入 Servlet 出口后才推进游标。
                        byte[] frame = bytes("id:" + (cursor + 1) + "\nevent:" + event.name()
                                + "\ndata:" + json.writeValueAsString(event.payload()) + "\n\n");
                        if (!store.deliver(scope, snapshot, () -> outlet.tryWrite(frame))) break;
                        cursor++;
                        lastCheck = lastWrite = System.nanoTime();
                        outlet.flush();
                    }
                }
                boolean caughtUp = connected && cursor >= snapshot.task().sequence();
                if (caughtUp && snapshot.task().status().terminal()) {
                    state = "OK";
                    break;
                }
                long now = System.nanoTime();
                if (now - lastCheck >= 1_000_000_000L) {
                    // 出口不可写时仍定期复核撤权，避免慢客户端无限保留旧任务。
                    if (!caughtUp) snapshot = store.poll(scope, id);
                    store.requireDelivery(scope, snapshot);
                    lastCheck = now;
                }
                if (connected && now - lastWrite >= 5_000_000_000L && outlet.tryWrite(HEARTBEAT)) {
                    outlet.flush();
                    lastWrite = now;
                }
                Thread.sleep(200);
                if (caughtUp) snapshot = store.poll(scope, id);
            }
        } catch (AccessDeniedException revoked) {
            state = "DENIED";
            // 只发无业务字段的关闭通知。出口仍不可写时直接关闭，由重连预检拒绝。
            try {
                if (outlet.tryWrite(ACCESS_CHANGED)) outlet.flush();
            } catch (IOException | UncheckedIOException | IllegalStateException disconnected) {
                // 浏览器已离开，订阅关闭不影响原任务。
            }
        } catch (IOException | UncheckedIOException disconnected) {
            // 容器负责关闭写入失败的连接。后台任务继续运行。
        } catch (InterruptedException stopped) {
            state = "CANCELLED";
            Thread.currentThread().interrupt();
        } catch (RuntimeException closed) {
            state = "FAILED";
        } finally {
            outlet.detached = true;
            complete(outlet.async);
            try {
                telemetry.stage(trace, "SSE_DELIVERY", "SUBSCRIBE", started, state, null);
            } finally {
                subscribers.release();
            }
        }
    }

    private static byte[] bytes(String frame) {
        return frame.getBytes(StandardCharsets.UTF_8);
    }

    /** 容器可能已因断线关闭上下文。完成响应不进入授权事务。 */
    private static void complete(AsyncContext async) {
        try {
            async.complete();
        } catch (IllegalStateException disconnected) {
            // 连接已结束。
        }
    }

    /** 容器回调只标记状态，由每条订阅的唯一工作线程写入，避免并发操作同一响应。 */
    private static final class Outlet implements WriteListener, AsyncListener {
        private final AsyncContext async;
        private final ServletOutputStream output;
        private volatile boolean detached;
        private volatile boolean started;

        private Outlet(AsyncContext async, ServletOutputStream output) {
            this.async = async;
            this.output = output;
        }

        private boolean ready() {
            return started && !detached && output.isReady();
        }

        /** 锁内再次检查出口。没有写入容量时立即返回，连接可写后再做授权事务。 */
        private boolean tryWrite(byte[] frame) {
            if (!ready()) return false;
            try {
                output.write(frame);
                return true;
            } catch (IOException disconnected) {
                throw new UncheckedIOException(disconnected);
            }
        }

        private void flush() throws IOException {
            if (ready()) output.flush();
        }

        @Override public void onWritePossible() { started = true; }
        @Override public void onError(Throwable disconnected) { detached = true; }
        @Override public void onComplete(AsyncEvent event) { detached = true; }
        @Override public void onTimeout(AsyncEvent event) {
            detached = true;
            complete(event.getAsyncContext());
        }
        @Override public void onError(AsyncEvent event) { detached = true; }
        @Override public void onStartAsync(AsyncEvent event) { }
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
