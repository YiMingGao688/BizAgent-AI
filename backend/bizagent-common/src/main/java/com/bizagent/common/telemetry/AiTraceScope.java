package com.bizagent.common.telemetry;

import org.slf4j.MDC;

/** 同步入口使用 MDC 关联日志。跨线程必须显式携带 Context 再绑定。 */
public final class AiTraceScope implements AutoCloseable {
    private static final ThreadLocal<AiTelemetry.Context> CURRENT = new ThreadLocal<>();
    private final AiTelemetry.Context prior;
    private final String priorLog;

    private AiTraceScope(AiTelemetry.Context context) {
        prior = CURRENT.get();
        priorLog = MDC.get("traceId");
        if (context == null) {
            CURRENT.remove();
            MDC.remove("traceId");
        } else {
            CURRENT.set(context);
            MDC.put("traceId", context.traceId());
        }
    }

    public static AiTraceScope bind(AiTelemetry.Context context) { return new AiTraceScope(context); }

    public static AiTelemetry.Context current() { return CURRENT.get(); }

    @Override
    public void close() {
        if (prior == null) CURRENT.remove(); else CURRENT.set(prior);
        if (priorLog == null) MDC.remove("traceId"); else MDC.put("traceId", priorLog);
    }
}
