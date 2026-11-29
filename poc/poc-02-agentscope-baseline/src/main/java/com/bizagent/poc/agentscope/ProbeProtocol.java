package com.bizagent.poc.agentscope;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** 应用层协议只传递已验证事实和状态，不暴露 SDK 类型。 */
public final class ProbeProtocol {

    private ProbeProtocol() {
    }

    /** 分析任务公开的终态。 */
    public enum Status {
        SUCCESS, DENIED, INVALID_RESULT, FAILED, TIMED_OUT, CANCELLED
    }

    /** 支付统计的固定口径。 */
    public enum SaleState {
        PAID
    }

    /** 仅保留应用订阅需要的事件类型。 */
    public enum EventType {
        ACCEPTED, TOOL_STARTED, TOOL_FINISHED, RESULT_AVAILABLE, TERMINAL
    }

    /**
     * 已通过权限校验的工具事实。库存和销售字段按工具类型使用。
     *
     * @param ref 应用分配的本次请求内证据标识
     * @param tool 产生该事实的授权只读工具
     * @param shopId 服务端核验的店铺
     * @param sku 库存工具返回的商品编码
     * @param date 数据日期或库存快照日期
     * @param availableStock 库存可售件数，销售结果无此值
     * @param grossPaid 销售支付金额，库存结果无此值
     * @param saleState 支付口径，库存结果无此值
     */
    public record Fact(String ref, String tool, String shopId, String sku, LocalDate date,
                       Integer availableStock, BigDecimal grossPaid, SaleState saleState) {
    }

    /**
     * 供应用界面追溯的最小证据。
     *
     * @param ref 结果使用的事实标识
     * @param tool 产生事实的工具
     */
    public record Evidence(String ref, String tool) {
    }

    /**
     * 由应用生成和校验的最小业务结果。
     *
     * @param requestId 服务端请求标识
     * @param status 可解释的当前终态
     * @param summary 应用根据校验结果生成的摘要
     * @param evidence 已验证证据
     * @param data 与证据逐项绑定的工具事实
     */
    public record Result(String requestId, Status status, String summary,
                         List<Evidence> evidence, List<Fact> data) {
    }

    /**
     * 候选 SSE 出口消费的应用事件，不包含原始模型文本。
     *
     * @param requestId 原分析任务标识
     * @param sequence 单任务内单调序号
     * @param type 应用已映射的事件类型
     * @param tool 当前获得授权的工具名称，未知工具不对外展示
     * @param status 终态或空值
     */
    public record Event(String requestId, int sequence, EventType type, String tool, Status status) {
    }
}
