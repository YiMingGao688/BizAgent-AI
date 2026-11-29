package com.bizagent.execution.api;

import com.bizagent.business.api.command.ReplenishmentOperations.Proposal;
import com.bizagent.business.api.command.ReplenishmentOperations.Receipt;

import java.time.Instant;
import java.util.List;

/** 执行中心只向有权用户公开当前状态、冻结事实和可用动作。 */
public final class ReplenishmentViews {
    private ReplenishmentViews() {}

    public static final String READ = "replenishment:read";
    public static final String SUBMIT = "replenishment:submit";
    public static final String APPROVE = "replenishment:approve";

    public enum State { PREVIEW, PENDING, APPROVED, EXECUTING, EXECUTED, REJECTED, INVALIDATED, RETRYABLE, VERIFYING }
    public enum Action { SUBMIT, APPROVE, REJECT, RECOVER, RETRY }

    /** @param chunkId 可信制度切片，当前可见时用于鉴权下载
     *  @param versionId 来源文件版本标识
     *  @param documentName 文件名称
     *  @param version 文件对用户可见的版本号
     *  @param page 原件物理页号
     */
    public record Citation(String chunkId, long versionId, String documentName, int version, int page) {}

    /** @param analysisId 由应用核验所有权及终态的原分析任务
     *  @param proposal 当次分析取得的可信冻结参数
     *  @param citation 用于本次补货的已核验证据
     */
    public record Source(String analysisId, Proposal proposal, Citation citation) {}

    /** @param actorId 实际发起、审批、执行或恢复的主体
     *  @param actionCode 可追踪的变更、结果或拒绝
     *  @param note 审计说明或主管驳回原因
     *  @param createdAt 该事件实际提交时间
     */
    public record Audit(long actorId, String actionCode, String note, Instant createdAt) {}

    /**
     * @param id 预览和草案共用的稳定编号
     * @param analysisId 可关联原分析及工具证据的任务
     * @param proposal 分析与审批绑定的冻结业务参数
     * @param citation 当前仍可查看的知识引用，撤权后为空
     * @param state 当前审批或执行状态
     * @param revision 当前状态版本，审批请求须匹配
     * @param ownerId 确认提交的人员
     * @param approvedBy 产生正式批准的人员
     * @param approvedVersion 唯一批准版本
     * @param attempts 已领取次数，最多两次
     * @param expiresAt 首次确认起 24 小时
     * @param reason 失效、驳回或故障的说明
     * @param actions 当前用户能发起的动作
     * @param receipt 已提交事务中的待到货单
     * @param audit 当前草案的审计记录，列表不加载细节
     */
    public record Draft(String id, String analysisId, Proposal proposal, Citation citation, State state, int revision,
                        long ownerId, Long approvedBy, Integer approvedVersion, int attempts, Instant expiresAt,
                        String reason, List<Action> actions, Receipt receipt, List<Audit> audit) {}
}
