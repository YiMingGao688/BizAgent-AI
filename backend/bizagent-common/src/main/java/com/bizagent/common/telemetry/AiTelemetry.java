package com.bizagent.common.telemetry;

import java.time.Instant;
import java.util.UUID;

/** 仅在应用边界传递脱敏计量上下文。租户和店铺须由调用方从当前 IAM 得到。 */
public interface AiTelemetry {
    enum Kind { CHAT, EMBEDDING, REWRITE, RERANK }

    /**
     * 在出站前预占任务、会话及租户预算。
     * @param context 已授权范围及追踪标识
     * @param kind 模型调用阶段
     * @param model 受信任的模型目录键或固定供应商模型 ID
     * @param inputBound 保守的输入容量上限
     * @param outputBound 保守的生成容量上限
     * @return 只能结算一次的预占凭证
     * @throws BudgetExceeded 预算不足或无法安全预占
     */
    Ticket reserve(Context context, Kind kind, String model, int inputBound, int outputBound);

    /** 保存一次阶段的时间、状态和白名单原因。遥测写入不得影响领域事务。 */
    void stage(Context context, String stage, String label, Instant started, String status, String reason);

    /** 在已授权范围创建追踪。只读旧任务的界面不生成一次新的 Agent 运行。 */
    void begin(Context context, String origin, Instant started);

    /** 记录应用真实终态。SSE 重连无权改变任务终态。 */
    void complete(Context context, String state, Instant started);

    /** @param traceId 服务端生成的追踪 UUID
     *  @param sessionId 已授权业务会话 UUID
     *  @param tenantId 当前租户
     *  @param shopId 当前店铺
     *  @param manualModel 本任务经验证保留的选模键
     */
    record Context(String traceId, String sessionId, long tenantId, long shopId, String manualModel) {
        public static Context standalone(long tenant, long shop) {
            String id = UUID.randomUUID().toString();
            return new Context(id, id, tenant, shop, null);
        }
    }

    /** @param input 在供应商响应中明示的输入 Token
     *  @param output 明示的输出 Token，纯输入接口由固定契约填 0
     *  @param cached 明示的缓存命中 Token，缺失为空
     */
    record Tokens(Integer input, Integer output, Integer cached) {}

    interface Ticket {
        void finish(Tokens tokens, String state, String reason);
    }

    final class BudgetExceeded extends RuntimeException {
        public BudgetExceeded() { super("MODEL_BUDGET_EXCEEDED"); }
    }
}
