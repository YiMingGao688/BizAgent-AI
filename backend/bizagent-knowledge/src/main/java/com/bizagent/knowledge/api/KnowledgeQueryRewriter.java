package com.bizagent.knowledge.api;

import com.bizagent.knowledge.api.KnowledgeQueries.RewriteContext;

/** 复用应用已配置的真实对话模型，重写器只能建议检索补充词。 */
public interface KnowledgeQueryRewriter {
    /** 对一轮已授权的原问和受限上下文提供补充词。配置缺失或超出额度时返回状态。 */
    Reply rewrite(String question, RewriteContext context);

    /** @param terms 需要独立校验的检索补充词
     *  @param usage 实际调用证据，未发请求时为空
     *  @param notice 不可用、异常或没有可靠重写时的公开状态
     */
    record Reply(String terms, ModelCall usage, String notice) {}

    /** @param stage 真实模型所在的阶段
     *  @param model 实际请求的模型 ID
     *  @param inputTokens 供应商返回的输入 Token，缺失时为空
     *  @param outputTokens 供应商返回的输出 Token，缺失时为空
     *  @param elapsedMs 供应商请求耗时
     *  @param outcome 请求的公开结果
     */
    record ModelCall(String stage, String model, Integer inputTokens, Integer outputTokens, long elapsedMs, String outcome) {}
}
