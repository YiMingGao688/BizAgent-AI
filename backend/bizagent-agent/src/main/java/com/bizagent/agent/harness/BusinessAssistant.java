package com.bizagent.agent.harness;

import com.bizagent.agent.dto.AgentAnswer;
import com.bizagent.agent.dto.AgentAnswer.ModelState;
import com.bizagent.agent.dto.ConversationViews.ToolStep;
import com.bizagent.agent.dto.ConversationViews.TurnContext;
import com.bizagent.agent.governance.ModelJournal;
import com.bizagent.agent.governance.ModelRouter;
import com.bizagent.agent.mcp.SupplierMcpClient;
import com.bizagent.common.telemetry.AiTelemetry;
import com.bizagent.common.telemetry.AiTraceScope;
import com.bizagent.business.api.query.BusinessQueries;
import com.bizagent.common.error.InvalidRequestException;
import com.bizagent.iam.api.IamRequestAccess;
import com.bizagent.iam.api.IamSession;
import com.bizagent.knowledge.api.KnowledgeQueries;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/** 在已授权店铺内提供一次只读业务问答。 */
@Service
@Profile("local & !demo & !prod & !production")
public final class BusinessAssistant {
    private final ModelRouter router;
    private final ModelJournal journal;
    private final BusinessHarness harness;
    private final KnowledgeQueries knowledge;
    private final SupplierMcpClient suppliers;

    BusinessAssistant(ModelRouter router, ModelJournal journal, BusinessQueries queries, JsonMapper json, KnowledgeQueries knowledge,
                      SupplierMcpClient suppliers, Environment environment) {
        this.router = router;
        this.journal = journal;
        this.harness = new BusinessHarness(queries, json, BusinessHarness.DEADLINE,
                environment.getProperty("bizagent.ui.layout.repair", Boolean.class, false),
                environment.getProperty("bizagent.ui.layout.diagnostics", Boolean.class, false));
        this.knowledge = knowledge;
        this.suppliers = suppliers;
    }

    /**
     * 校验当前店铺的经营权限后返回模型配置状态。
     *
     * @param access IAM 请求视图
     * @param tenantId 页面预期租户，不赋予授权
     * @param shopId 页面预期店铺，不赋予授权
     * @return 当前可控模型或真实模型配置状态
     * @throws org.springframework.security.access.AccessDeniedException 经营权限不足或范围不一致
     */
    public ModelState status(IamSession access, long tenantId, long shopId) {
        access.requireShop(IamSession.DASHBOARD_READ, tenantId, shopId);
        return router.status(tenantId);
    }

    /**
     * 核对请求范围，运行一次 Harness，并返回经当前授权复核的业务结果。
     *
     * @param access 当前请求已认证的 IAM 视图
     * @param recheck 供模型和工具线程复核账号、角色及 Session 选择的入口
     * @param tenantId 浏览器显示的预期租户
     * @param shopId 浏览器显示的预期店铺
     * @param sessionRef 后端创建的匿名用量关联 UUID，用于合并单轮入口的会话额度
     * @param question 用户本轮提问
     * @return 固定协议的答案，或需要用户补足的信息
     * @throws InvalidRequestException 缺少范围、问题为空或超过 400 字
     * @throws org.springframework.security.access.AccessDeniedException 无法查询当前店铺
     * @throws AssistantFailure 模型不可用、超时或证据校验失败
     */
    public AgentAnswer ask(IamSession access, IamRequestAccess recheck, Long tenantId, Long shopId, UUID sessionRef, String question) {
        if (tenantId == null || shopId == null) {
            throw new InvalidRequestException("请先选择当前租户和店铺。");
        }
        access.requireShop(IamSession.DASHBOARD_READ, tenantId, shopId);
        String trimmed = validateQuestion(question);
        var context = new AiTelemetry.Context(UUID.randomUUID().toString(), sessionRef.toString(), tenantId, shopId, null);
        var start = Instant.now();
        journal.begin(context, "CHAT", start);
        journal.stage(context, "REQUEST", null, start, "ACCEPTED", null);
        try (var ignored = AiTraceScope.bind(context)) {
            var answer = runTask(access, recheck, trimmed, context.traceId(), TurnContext.EMPTY, step -> {}, BusinessHarness.DEADLINE);
            journal.complete(context, "SUCCEEDED", start);
            journal.stage(context, "RESPONSE", null, Instant.now(), "OK", answer.status().name());
            return answer;
        } catch (RuntimeException failed) {
            String reason = failed instanceof AssistantFailure guarded ? guarded.reason().name() : "UNEXPECTED";
            journal.stage(context, "RESPONSE", null, Instant.now(), "FAILED", reason);
            journal.complete(context, "TIMED_OUT".equals(reason) ? "TIMED_OUT" : "FAILED", start);
            throw failed;
        }
    }

    /**
     * 以任务绑定的授权和有限指代运行短生命周期 Harness，返回已核验证据的结果。
     *
     * @param access 本轮可信用户及店铺范围
     * @param recheck 运行、工具及结果交付前的当前授权复核
     * @param question 已受理的本轮问题
     * @param taskId 持久化任务标识，贯穿工具引用及运行日志
     * @param memory 从已核验历史重新装配的 SKU 和统计窗口
     * @param progress 只接收应用确认的工具名称和执行阶段
     * @param remaining 受理时限中的剩余分析时间
     * @return 不含模型原始内容的结构化答案
     * @throws AssistantFailure 模型不可用、授权变化、超时或证据无法核验
     * @throws InvalidRequestException 问题为空或超过 400 字
     */
    public AgentAnswer runTask(IamSession access, IamRequestAccess recheck, String question, String taskId,
                               TurnContext memory, Consumer<ToolStep> progress, Duration remaining) {
        long started = System.nanoTime();
        String trimmed = validateQuestion(question);
        var state = status(access, access.tenant().id(), access.shop().id());
        if (remaining.isZero() || remaining.isNegative()) {
            throw new AssistantFailure(AssistantFailure.Reason.TIMED_OUT);
        }
        var context = AiTraceScope.current();
        if (context == null) throw new AssistantFailure(AssistantFailure.Reason.MODEL_UNAVAILABLE);
        if (context.manualModel() != null) router.manual(recheck.current(), context.manualModel());
        var turn = new BusinessTurn(access, recheck, taskId, memory, progress, knowledge, journal, suppliers);
        var plan = router.pick(context, true, trimmed, memory);
        if (plan.primary() == null || "UNAVAILABLE".equals(state.mode()) && context.manualModel() == null) {
            throw new AssistantFailure(plan.blockedByBudget() ? AssistantFailure.Reason.MODEL_BUDGET_EXCEEDED
                    : AssistantFailure.Reason.MODEL_UNAVAILABLE);
        }
        var available = remaining.minusNanos(System.nanoTime() - started);
        if (available.isZero() || available.isNegative()) throw new AssistantFailure(AssistantFailure.Reason.TIMED_OUT);
        return harness.run(turn, trimmed, new RoutedModel(router, journal, turn, plan), available);
    }

    /**
     * 返回具备手动选模权限的当前用户可用目录。
     * @param access 当前 IAM 视图
     * @param tenant 预期租户
     * @param shop 预期店铺
     * @return 未启用 MANUAL 或未授权时为空
     * @throws org.springframework.security.access.AccessDeniedException 经营权限失效或范围错配
     */
    public List<ModelRouter.ModelOption> options(IamSession access, long tenant, long shop) {
        access.requireShop(IamSession.DASHBOARD_READ, tenant, shop);
        return router.manualOptions(access);
    }

    /** 对传统单轮入口和持久任务应用同一问题长度限制。 */
    private String validateQuestion(String question) {
        String value = question == null ? "" : question.strip();
        if (value.isBlank() || value.codePointCount(0, value.length()) > 400) {
            throw new InvalidRequestException("请输入 1 至 400 字的经营问题。");
        }
        return value;
    }
}
