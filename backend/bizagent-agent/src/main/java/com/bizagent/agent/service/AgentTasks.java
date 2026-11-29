package com.bizagent.agent.service;

import com.bizagent.agent.dto.ConversationViews.Task;
import com.bizagent.agent.dto.ConversationViews.TaskStatus;
import com.bizagent.agent.harness.AssistantFailure;
import com.bizagent.agent.harness.BusinessAssistant;
import com.bizagent.agent.governance.ModelRouter;
import com.bizagent.common.telemetry.AiTelemetry;
import com.bizagent.common.telemetry.AiTraceScope;
import com.bizagent.agent.service.AgentConversationStore.Scope;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** 单实例任务受理、领取和取消，订阅者不持有运行控制权。 */
@Service
@DependsOnDatabaseInitialization
@Profile("local & !demo & !prod & !production")
public class AgentTasks {
    private static final Logger LOG = LoggerFactory.getLogger(AgentTasks.class);
    private static final Duration DEADLINE = Duration.ofSeconds(45);
    private final AgentConversationStore store;
    private final BusinessAssistant assistant;
    private final ModelRouter router;
    private final AiTelemetry telemetry;
    private final Map<String, FutureTask<Void>> active = new ConcurrentHashMap<>();
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(0, 5, 30, TimeUnit.SECONDS,
            new SynchronousQueue<>(), Thread.ofPlatform().name("bizagent-analysis-", 0).factory());

    AgentTasks(AgentConversationStore store, BusinessAssistant assistant, ModelRouter router, AiTelemetry telemetry) {
        this.store = store;
        this.assistant = assistant;
        this.router = router;
        this.telemetry = telemetry;
    }

    @PostConstruct
    void recover() {
        store.interruptUnfinished();
    }

    @PreDestroy
    void shutdown() {
        workers.shutdownNow();
    }

    /**
     * 原子接受问题与客户端幂等标识。只有首次提交会调度单个后台运行者。
     *
     * @param scope 当前数据库授权与原 HTTP Session 绑定
     * @param conversationId 当前用户的会话
     * @param clientRequestId 会话内重发时复用的请求标识
     * @param question 本轮问题
     * @param modelKey 经服务端目录复核的可选手动选型
     * @return 受理或已存在的任务快照
     * @throws ResponseStatusException 会话不可见、存在活跃任务或重发内容不一致
     * @throws AccessDeniedException 提交时当前范围失效
     */
    public Task submit(Scope scope, String conversationId, String clientRequestId, String question, String modelKey) {
        long deadline = System.nanoTime() + DEADLINE.toNanos();
        var start = Instant.now();
        var current = scope.check(scope.hasInventory());
        String requested = router.manual(current, modelKey);
        var model = assistant.status(current, current.tenant().id(), current.shop().id());
        var result = store.submit(scope, conversationId, clientRequestId, question, model, requested);
        if (!result.created()) return result.task();
        var task = result.task();
        var trace = new AiTelemetry.Context(task.id(), conversationId, current.tenant().id(), current.shop().id(), requested);
        telemetry.begin(trace, "CHAT", start);
        telemetry.stage(trace, "REQUEST", null, start, "ACCEPTED", null);
        var worker = new FutureTask<Void>(() -> {
            run(scope, task, deadline, trace, start);
            return null;
        });
        active.put(task.id(), worker);
        try {
            workers.execute(worker);
            return task;
        } catch (RejectedExecutionException busy) {
            active.remove(task.id(), worker);
            store.stop(task.id(), TaskStatus.FAILED, "CAPACITY");
            telemetry.complete(trace, "FAILED", start);
            return get(scope, task.id());
        }
    }

    /**
     * 按当前归属与权限读取持久任务状态，无需运行模型。
     *
     * @param scope 服务端确认的主体和店铺
     * @param id 目标任务
     * @return 带公开工具进度和已验证答复的最新状态
     * @throws ResponseStatusException 未找到当前范围内的任务
     * @throws AccessDeniedException 无权读取该任务的业务范围
     */
    public Task get(Scope scope, String id) {
        return store.load(scope, id).task();
    }

    /**
     * 将仍在受理或执行的任务提交为取消，再中断对应的框架运行。
     * 已完成任务返回原终态，重复取消不会改变结果。
     *
     * @param scope 服务端确认的主体和店铺
     * @param id 目标任务
     * @return 原任务最新终态
     * @throws ResponseStatusException 未找到当前范围内的任务
     * @throws AccessDeniedException 无权取消该任务
     */
    public Task cancel(Scope scope, String id) {
        var task = store.load(scope, id);
        scope.check(task.inventoryScope());
        if (!task.task().status().terminal() && store.stop(id, TaskStatus.CANCELLED, "CANCELLED")) {
            var worker = active.remove(id);
            if (worker != null) worker.cancel(true);
            var actor = scope.initial();
            var trace = new AiTelemetry.Context(id, task.task().conversationId(), actor.tenant().id(), actor.shop().id(), null);
            telemetry.complete(trace, "CANCELLED", Instant.now());
        }
        return get(scope, id);
    }

    /** 在已确认任务的事务提交后领取。结果、取消、超时和异常竞争同一个终态条件。 */
    private void run(Scope scope, Task task, long deadline, AiTelemetry.Context trace, Instant accepted) {
        String id = task.id();
        String finalState = "FAILED";
        try (var ignored = AiTraceScope.bind(trace)) {
            if (!store.start(id)) {
                finalState = "CANCELLED";
                return;
            }
            scope.check(scope.hasInventory());
            var memory = store.memory(scope, task.conversationId());
            // 新授予的权限只影响下次受理，已开始的任务保持原始工具集合。
            var answer = assistant.runTask(scope.initial(), scope.recheck(), task.question(), id, memory,
                    step -> store.step(id, step), Duration.ofNanos(deadline - System.nanoTime()));
            if (System.nanoTime() >= deadline) {
                store.stop(id, TaskStatus.TIMED_OUT, "TIMED_OUT");
                finalState = "TIMED_OUT";
            } else {
                var finishing = Instant.now();
                boolean completed = store.succeed(scope, id, answer);
                telemetry.stage(trace, "RESPONSE", null, finishing, completed ? "OK" : "DISCARDED", answer.status().name());
                finalState = completed ? "SUCCEEDED" : "CANCELLED";
            }
        } catch (AssistantFailure failure) {
            var reason = failure.reason();
            var state = reason == AssistantFailure.Reason.TIMED_OUT ? TaskStatus.TIMED_OUT : TaskStatus.FAILED;
            finalState = store.stop(id, state, reason.name()) ? state.name() : "CANCELLED";
            telemetry.stage(trace, "RESPONSE", null, Instant.now(), "FAILED", reason.name());
        } catch (AccessDeniedException revoked) {
            store.stop(id, TaskStatus.FAILED, "DENIED");
            telemetry.stage(trace, "RESPONSE", null, Instant.now(), "DENIED", "AUTHORIZATION_CHANGED");
        } catch (RuntimeException failure) {
            LOG.warn("经营任务异常 taskId={} type={}", id, failure.getClass().getSimpleName());
            store.stop(id, TaskStatus.FAILED, "UNEXPECTED");
            telemetry.stage(trace, "RESPONSE", null, Instant.now(), "FAILED", "UNEXPECTED");
        } finally {
            active.remove(id);
            telemetry.complete(trace, finalState, accepted);
        }
    }
}
