package com.bizagent.knowledge.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.Instant;
import java.util.List;

/** 任务栅栏和 Outbox 的持久化。所有改变任务归属、重试或发布的动作都在同一业务事务执行。 */
public interface KnowledgeIngestMapper {
    String JOB = """
            SELECT t.version_id,v.document_id,d.tenant_id,t.request_shop_id,t.request_user_id,t.request_auth_version,
                   t.trace_id,t.dispatch_id,t.stage,t.cycle_attempts,t.run_token,t.lease_until,t.accepted_at,t.paid_hold,
                   v.status AS version_status,d.deleted_at
            FROM kb_ingest_task t JOIN kb_version v ON v.id=t.version_id JOIN kb_document d ON d.id=v.document_id
            """;
    String OUTBOX = """
            SELECT id,version_id,trace_id,kind,state,available_at,send_attempts,replays,created_at,sent_at
            FROM kb_ingest_outbox
            """;

    /** @param versionId 入库任务及原件版本主键
     *  @param documentId 版本所属文档
     *  @param tenantId 从文档推导的可信租户
     *  @param requestShopId 受理时的授权店铺，旧数据为空
     *  @param requestUserId 受理时的管理者，旧数据为空
     *  @param requestAuthVersion 受理时的身份版本
     *  @param traceId 每次人工受理的固定追踪标识
     *  @param dispatchId 唯一可领取该任务的消息键
     *  @param stage 入库进度
     *  @param cycleAttempts 最近人工受理后的领取次数
     *  @param runToken 当前工作者栅栏
     *  @param leaseUntil 当前栅栏的过期时间
     *  @param acceptedAt 本轮受理时间
     *  @param paidHold 可能已消耗付费模型额度
     *  @param versionStatus 版本对检索的可见性状态
     *  @param deletedAt 文档逻辑删除时间
     */
    record Job(long versionId, long documentId, long tenantId, Long requestShopId, Long requestUserId,
               Integer requestAuthVersion, String traceId, String dispatchId, String stage, int cycleAttempts,
               String runToken, Instant leaseUntil, Instant acceptedAt, boolean paidHold, String versionStatus, Instant deletedAt) {}

    /** @param id 事件唯一键，唯一消息正文
     *  @param versionId 事件关联任务
     *  @param traceId 事件生成时的受理追踪号
     *  @param kind 入库触发或死信通知
     *  @param state 中继送达状态
     *  @param availableAt 本事件允许发送时间
     *  @param sendAttempts 实际发送尝试
     *  @param replays Broker 已接收后因长期无人领取而重新投递的次数
     *  @param createdAt 事件提交的时间
     *  @param sentAt 最近一次被 Broker 接收的时间
     */
    record Event(String id, long versionId, String traceId, String kind, String state, Instant availableAt, int sendAttempts,
                 int replays, Instant createdAt, Instant sentAt) {}

    @Select(JOB + " WHERE t.version_id=#{version}")
    Job job(@Param("version") long version);

    /** 取跨文档修改共享的锁，发布、撤销及租约恢复据此串行化。 */
    @Select(JOB + " WHERE t.version_id=#{version} FOR UPDATE")
    Job lock(@Param("version") long version);

    @Select(OUTBOX + " WHERE id=#{id}")
    Event event(@Param("id") String id);

    @Select(OUTBOX + " WHERE state='PENDING' AND available_at<=CURRENT_TIMESTAMP(3) ORDER BY available_at,id LIMIT 8")
    List<Event> pending();

    @Select(JOB + " WHERE t.lease_until<=CURRENT_TIMESTAMP(3) AND v.status='PROCESSING' ORDER BY t.lease_until LIMIT 8")
    List<Job> expired();

    /** 已收到发布确认且迟迟无人领取的触发消息，允许有限次数补发。 */
    @Select("""
            SELECT o.id,o.version_id,o.trace_id,o.kind,o.state,o.available_at,o.send_attempts,o.replays,o.created_at,o.sent_at
            FROM kb_ingest_outbox o JOIN kb_ingest_task t ON t.version_id=o.version_id AND t.dispatch_id=o.id
            WHERE o.state='SENT' AND o.kind='INGEST' AND o.sent_at<=#{before} AND t.stage IN ('QUEUED','RETRY_WAIT')
            ORDER BY o.sent_at LIMIT 8
            """)
    List<Event> overdue(@Param("before") Instant before);

    @Insert("INSERT INTO kb_ingest_outbox(id,version_id,trace_id,kind,available_at) VALUES(#{id},#{version},#{trace},#{kind},#{at})")
    void addEvent(@Param("id") String id, @Param("version") long version, @Param("trace") String trace,
                  @Param("kind") String kind, @Param("at") Instant at);

    @Update("""
            UPDATE kb_ingest_task SET stage='QUEUED',error_code=NULL,request_user_id=#{user},request_shop_id=#{shop},
                request_auth_version=#{auth},trace_id=#{trace},dispatch_id=#{event},accepted_at=#{at},cycle_attempts=0,
                lease_until=NULL,run_token=NULL
            WHERE version_id=#{version} AND paid_hold=FALSE AND stage IN ('UPLOADING','FAILED')
            """)
    int enqueue(@Param("version") long version, @Param("user") long user, @Param("shop") long shop,
                @Param("auth") int auth, @Param("trace") String trace, @Param("event") String event, @Param("at") Instant at);

    /** 持有行锁时从单一有效消息领取一次，并生成新的栅栏。 */
    @Update("""
            UPDATE kb_ingest_task SET stage='PARSING',error_code=NULL,run_token=#{token},lease_until=#{until},
                attempts=attempts+1,cycle_attempts=cycle_attempts+1
            WHERE version_id=#{version} AND dispatch_id=#{event} AND run_token IS NULL AND stage IN ('QUEUED','RETRY_WAIT')
            """)
    int claim(@Param("version") long version, @Param("event") String event, @Param("token") String token, @Param("until") Instant until);

    /** 已经过期或被替换的消费者无法续租、写入发布阶段或登记付费请求。 */
    @Update("""
            UPDATE kb_ingest_task t JOIN kb_version v ON v.id=t.version_id JOIN kb_document d ON d.id=v.document_id
            SET t.lease_until=#{until}, t.stage=#{phase}, t.paid_hold=COALESCE(#{paid},t.paid_hold)
            WHERE t.version_id=#{version} AND t.run_token=#{token} AND t.lease_until>CURRENT_TIMESTAMP(3)
              AND v.status='PROCESSING' AND d.deleted_at IS NULL
            """)
    int checkpoint(@Param("version") long version, @Param("token") String token, @Param("phase") String phase,
                   @Param("until") Instant until, @Param("paid") Boolean paid);

    @Update("""
            UPDATE kb_ingest_task SET stage='READY',error_code=NULL,run_token=NULL,lease_until=NULL,paid_hold=FALSE
            WHERE version_id=#{version} AND run_token=#{token} AND lease_until>CURRENT_TIMESTAMP(3)
            """)
    int finish(@Param("version") long version, @Param("token") String token);

    @Update("""
            UPDATE kb_ingest_task SET stage='RETRY_WAIT',error_code=#{reason},dispatch_id=#{event},run_token=NULL,lease_until=NULL
            WHERE version_id=#{version}
            """)
    void waitRetry(@Param("version") long version, @Param("event") String event, @Param("reason") String reason);

    @Update("""
            UPDATE kb_ingest_task SET stage='FAILED',error_code=#{reason},run_token=NULL,lease_until=NULL
            WHERE version_id=#{version}
            """)
    void fail(@Param("version") long version, @Param("reason") String reason);

    @Update("""
            UPDATE kb_ingest_outbox SET state='DONE' WHERE id=#{id} AND kind='INGEST' AND state<>'DONE'
            """)
    void consumed(@Param("id") String id);

    @Update("""
            UPDATE kb_ingest_outbox SET state=IF(state='DONE','DONE','SENT'),sent_at=CURRENT_TIMESTAMP(3),
                last_error=NULL,send_attempts=send_attempts+1 WHERE id=#{id} AND state IN ('PENDING','DONE')
            """)
    void sent(@Param("id") String id);

    @Update("""
            UPDATE kb_ingest_outbox SET available_at=#{next},last_error='MQ_SEND_FAILED',send_attempts=send_attempts+1
            WHERE id=#{id} AND state='PENDING'
            """)
    void sendLater(@Param("id") String id, @Param("next") Instant next);

    @Update("""
            UPDATE kb_ingest_outbox SET state='PENDING',available_at=CURRENT_TIMESTAMP(3),replays=replays+1
            WHERE id=#{id} AND state='SENT' AND replays=#{replays}
            """)
    void replay(@Param("id") String id, @Param("replays") int replays);

    /** 上传期间退出时保留原件键，人工可用同一份原件重试。不会中断已进入 Outbox 的任务。 */
    @Update("""
            UPDATE kb_version v JOIN kb_ingest_task t ON v.id=t.version_id
            SET v.status='FAILED',t.stage='FAILED',t.error_code='UPLOAD_INTERRUPTED'
            WHERE v.status='UPLOADING' AND t.updated_at<#{before}
            """)
    void expireUploads(@Param("before") Instant before);

    /** @param vectorSpace 受理时固定的向量空间
     *  @param inputSha256 当前有序批次的文本摘要
     *  @param vectorPayload 已核验向量的 JSON 暂存
     */
    record Batch(String vectorSpace, String inputSha256, String vectorPayload) {}

    /** 原版本、原切片顺序的批次可在重新领取后复用。 */
    @Select("""
            SELECT vector_space,input_sha256,vector_payload FROM kb_embedding_batch
            WHERE version_id=#{version} AND slice_offset=#{offset}
            """)
    Batch batch(@Param("version") long version, @Param("offset") int offset);

    /** 只在持有当前入库栅栏的事务内保存批次，提交后才允许后续索引操作。 */
    @Insert("""
            INSERT INTO kb_embedding_batch(version_id,slice_offset,vector_space,input_sha256,vector_payload)
            VALUES(#{version},#{offset},#{batch.vectorSpace},#{batch.inputSha256},#{batch.vectorPayload})
            """)
    void saveBatch(@Param("version") long version, @Param("offset") int offset, @Param("batch") Batch batch);

    @Delete("DELETE FROM kb_embedding_batch WHERE version_id=#{version}")
    void discardBatches(@Param("version") long version);

    /** 人工核对只解除已退出且待核对的原任务。受理与审计由调用事务原子提交。 */
    @Update("""
            UPDATE kb_ingest_task SET paid_hold=FALSE WHERE version_id=#{version}
              AND stage='FAILED' AND paid_hold=TRUE AND run_token IS NULL
            """)
    int releaseReviewedHold(@Param("version") long version);

    /** 记录人工核对人、原任务及新受理任务，不将外部编号发往模型或遥测。 */
    @Insert("""
            INSERT INTO kb_paid_retry_review(retry_trace_id,previous_trace_id,version_id,reviewer_id,provider_reference,reviewed_at)
            VALUES(#{retryTrace},#{originalTrace},#{version},#{user},#{reference},#{at})
            """)
    void recordPaidReview(@Param("retryTrace") String retryTrace, @Param("originalTrace") String originalTrace,
                          @Param("version") long version, @Param("user") long user,
                          @Param("reference") String reference, @Param("at") Instant at);
}
