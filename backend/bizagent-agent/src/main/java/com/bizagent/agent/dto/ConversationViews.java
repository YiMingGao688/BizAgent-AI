package com.bizagent.agent.dto;

import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.List;
import java.util.Set;

/** AI 工作区的会话、任务状态及安全进度协议。 */
public final class ConversationViews {
    private ConversationViews() {}

    /** @param id 会话唯一标识
     *  @param title 用户可修改的会话名称
     *  @param updatedAt 最近一次编辑或交互时间
     */
    public record Conversation(String id, String title, Instant updatedAt) {}

    public enum TaskStatus {
        ACCEPTED, RUNNING, SUCCEEDED, FAILED, TIMED_OUT, CANCELLED, INTERRUPTED;

        public boolean terminal() {
            return this != ACCEPTED && this != RUNNING;
        }
    }

    /** @param invocation 服务端分配的本轮工具序号
     *  @param tool 本轮获准的工具名称
     *  @param completed 工具是否已返回成功状态
     */
    public record ToolStep(int invocation, String tool, boolean completed) {}

    /** @param sku 最近一次核验得到的单一 SKU，范围不明确时为空
     *  @param days 最近一次核验得到的统计窗口，缺少单一口径时为空
     *  @param focus 最近一次核验成功的业务焦点，旧答复可以为空
     *  @param knowledgeQuery 最近一轮含当前可见引用的单一检索话题
     *  @param history 同一会话经重新授权后交给模型的有限问答及其来源
     */
    public record TurnContext(String sku, Integer days, AgentAnswer.Focus focus, String knowledgeQuery, RecentHistory history) {
        public static final TurnContext EMPTY = new TurnContext(null, null, null);

        public TurnContext(String sku, Integer days, AgentAnswer.Focus focus) {
            this(sku, days, focus, null);
        }

        public TurnContext(String sku, Integer days, AgentAnswer.Focus focus, String knowledgeQuery) {
            this(sku, days, focus, knowledgeQuery, RecentHistory.EMPTY);
        }
    }

    /** @param question 前一轮用户问题的限长文本，只用于理解指代
     *  @param summary 服务端从已验证结果生成的限长摘要，只用于理解指代
     */
    public record HistoryTurn(String question, String summary) {}

    /** @param turns 按时间排序的同会话问答
     *  @param permissions 复用问答及结构化指代须继续具备的权限
     *  @param citations 模型调用和工具执行前须继续核验的知识切片标识
     */
    public record RecentHistory(List<HistoryTurn> turns, Set<String> permissions, List<String> citations) {
        public static final RecentHistory EMPTY = new RecentHistory(List.of(), Set.of(), List.of());

        public RecentHistory {
            turns = List.copyOf(turns);
            permissions = Set.copyOf(permissions);
            citations = List.copyOf(citations);
        }
    }

    /** @param id 分析任务标识
     *  @param conversationId 所属会话标识
     *  @param status 最新任务状态
     *  @param model 当前任务选用的模型
     *  @param question 本轮持久化的用户输入
     *  @param steps 本轮白名单工具的公开执行状态
     *  @param result 终态事务保存的已核验答复
     *  @param error 公开终态错误码，成功时为空
     *  @param sequence 当前可重放的最新 SSE 序号
     */
    public record Task(String id, String conversationId, TaskStatus status, AgentAnswer.ModelState model,
                       String question, List<ToolStep> steps, JsonNode result, String error, int sequence) {}

    /** @param taskId 所属任务标识
     *  @param step 安全工具状态，非工具事件为空
     *  @param result 已核验答复，仅结果事件含有
     *  @param error 公开终态错误码，正常状态为空
     */
    public record Event(String taskId, ToolStep step, JsonNode result, String error) {}
}
