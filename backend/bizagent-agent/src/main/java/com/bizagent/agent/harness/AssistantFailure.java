package com.bizagent.agent.harness;

import org.springframework.http.HttpStatus;

/** 单轮失败只允许下列固定信息进入 Web 响应。 */
public final class AssistantFailure extends RuntimeException {
    private final Reason reason;

    AssistantFailure(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }

    public enum Reason {
        DENIED(HttpStatus.FORBIDDEN, "当前会话的店铺或查询权限已变化，请确认授权范围。"),
        REJECTED_TOOL(HttpStatus.UNPROCESSABLE_ENTITY, "本轮包含未获准的工具或参数，未交付业务结果。"),
        TOOL_LIMIT(HttpStatus.UNPROCESSABLE_ENTITY, "本轮达到 8 次工具调用上限，请缩小问题范围。"),
        INVALID_RESULT(HttpStatus.BAD_GATEWAY, "未能核验模型返回的证据，请换一种问法。"),
        MODEL_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "经营助手暂不可用，仍可通过工作台查询经营数据。"),
        MODEL_BUDGET_EXCEEDED(HttpStatus.TOO_MANY_REQUESTS, "当前任务、会话或租户的模型额度不足。"),
        TIMED_OUT(HttpStatus.GATEWAY_TIMEOUT, "分析超时，请缩小查询范围后重试。"),
        SKU_NOT_FOUND(HttpStatus.NOT_FOUND, "当前店铺没有找到该 SKU，请检查编码。");

        private final HttpStatus status;
        private final String message;

        Reason(HttpStatus status, String message) {
            this.status = status;
            this.message = message;
        }

        public HttpStatus status() { return status; }
        public String message() { return message; }
    }
}
