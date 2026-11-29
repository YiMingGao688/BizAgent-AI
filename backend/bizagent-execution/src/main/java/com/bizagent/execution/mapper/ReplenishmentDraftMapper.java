package com.bizagent.execution.mapper;

import com.bizagent.execution.api.ReplenishmentViews.Audit;
import com.bizagent.execution.api.ReplenishmentViews.State;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.Instant;
import java.util.List;

/** 以草案行锁和版本条件写入本地状态。租户、店铺来自当前鉴权视图。 */
@Mapper
public interface ReplenishmentDraftMapper {
    String COLUMNS = """
            id,tenant_id,shop_id,owner_id,analysis_id,sku_id,CAST(frozen AS CHAR) AS frozen,state,revision,
            approved_by,approved_version,attempts,attempt_token,expires_at,reason
            """;

    @Select("SELECT " + COLUMNS + " FROM exec_replenishment_draft WHERE tenant_id=#{tenant} AND shop_id=#{shop} AND id=#{id}")
    Row find(@Param("tenant") long tenant, @Param("shop") long shop, @Param("id") String id);

    @Select("SELECT " + COLUMNS + " FROM exec_replenishment_draft WHERE tenant_id=#{tenant} AND shop_id=#{shop} AND id=#{id} FOR UPDATE")
    Row lock(@Param("tenant") long tenant, @Param("shop") long shop, @Param("id") String id);

    @Select("SELECT " + COLUMNS + """
             FROM exec_replenishment_draft WHERE tenant_id=#{tenant} AND shop_id=#{shop} AND owner_id=#{owner}
               AND analysis_id=#{analysis}
            """)
    Row byAnalysis(@Param("tenant") long tenant, @Param("shop") long shop, @Param("owner") long owner,
                   @Param("analysis") String analysis);

    @Select("SELECT " + COLUMNS + """
             FROM exec_replenishment_draft WHERE tenant_id=#{tenant} AND shop_id=#{shop}
               AND (owner_id=#{user} OR (#{reviewer}=TRUE AND state<>'PREVIEW'))
               AND state<>'PREVIEW' ORDER BY created_at DESC, id DESC LIMIT 50
            """)
    List<Row> list(@Param("tenant") long tenant, @Param("shop") long shop, @Param("user") long user,
                   @Param("reviewer") boolean reviewer);

    /** 同一人的同一分析结果只保留一份预览与后续草案。 */
    @Insert("""
            INSERT INTO exec_replenishment_draft(id,tenant_id,shop_id,owner_id,analysis_id,sku_id,frozen,state)
            VALUES(#{id},#{tenant},#{shop},#{owner},#{analysis},#{sku},CAST(#{frozen} AS JSON),'PREVIEW')
            ON DUPLICATE KEY UPDATE id=id
            """)
    void preview(@Param("id") String id, @Param("tenant") long tenant, @Param("shop") long shop,
                 @Param("owner") long owner, @Param("analysis") String analysis, @Param("sku") long sku,
                 @Param("frozen") String frozen);

    /** 请求标识永久绑定。只有实际推进审批的键是生效提交，其余键为重放别名。 */
    @Insert("""
            INSERT INTO exec_replenishment_submission(tenant_id,owner_id,client_key,draft_id,confirmed)
            VALUES(#{tenant},#{owner},#{key},#{id},IF(#{confirmed},TRUE,NULL)) ON DUPLICATE KEY UPDATE client_key=client_key
            """)
    void bindSubmission(@Param("tenant") long tenant, @Param("owner") long owner, @Param("key") String key,
                        @Param("id") String id, @Param("confirmed") boolean confirmed);

    @Select("""
            SELECT draft_id FROM exec_replenishment_submission
            WHERE tenant_id=#{tenant} AND owner_id=#{owner} AND client_key=#{key}
            """)
    String submission(@Param("tenant") long tenant, @Param("owner") long owner, @Param("key") String key);

    @Update("""
            UPDATE exec_replenishment_draft SET state='PENDING',revision=revision+1,expires_at=#{expiry}
            WHERE id=#{id} AND state='PREVIEW' AND revision=#{revision}
            """)
    int submit(@Param("id") String id, @Param("revision") int revision, @Param("expiry") Instant expiry);

    @Update("""
            UPDATE exec_replenishment_draft SET state='APPROVED',approved_by=#{actor},
                   approved_version=revision+1,revision=revision+1
            WHERE id=#{id} AND state='PENDING' AND revision=#{revision}
            """)
    int approve(@Param("id") String id, @Param("revision") int revision, @Param("actor") long actor);

    @Update("""
            UPDATE exec_replenishment_draft SET state='EXECUTING',revision=revision+1,
                   attempt_token=#{token},attempts=attempts+1,reason=NULL
            WHERE id=#{id} AND revision=#{revision} AND state IN ('APPROVED','RETRYABLE') AND attempts<2
            """)
    int claim(@Param("id") String id, @Param("revision") int revision, @Param("token") String token);

    /** 调用方持有当前草案行锁并在服务端验证具体状态转移。 */
    @Update("""
            UPDATE exec_replenishment_draft SET state=#{state},revision=revision+1,reason=#{reason},attempt_token=NULL
            WHERE id=#{id} AND revision=#{revision}
            """)
    int transition(@Param("id") String id, @Param("revision") int revision, @Param("state") State state,
                   @Param("reason") String reason);

    @Insert("""
            INSERT INTO exec_replenishment_audit(tenant_id,shop_id,draft_id,actor_id,action_code,note)
            VALUES(#{tenant},#{shop},#{id},#{actor},#{action},#{note})
            """)
    void audit(@Param("tenant") long tenant, @Param("shop") long shop, @Param("id") String id,
               @Param("actor") long actor, @Param("action") String action, @Param("note") String note);

    @Select("""
            SELECT actor_id,action_code,note,created_at FROM exec_replenishment_audit
            WHERE tenant_id=#{tenant} AND shop_id=#{shop} AND draft_id=#{id} ORDER BY id DESC LIMIT 100
            """)
    List<Audit> auditTrail(@Param("tenant") long tenant, @Param("shop") long shop, @Param("id") String id);

    /** @param id 预览及草案编号
     *  @param tenantId 可信租户
     *  @param shopId 可信店铺
     *  @param ownerId 发起人
     *  @param analysisId 可信分析任务
     *  @param skuId 冻结 SKU 主键
     *  @param frozen 应用生成的冻结参数与引用 JSON
     *  @param state 当前审批执行状态
     *  @param revision 当前并发版本
     *  @param approvedBy 独立批准者
     *  @param approvedVersion 已批准参数的执行依据
     *  @param attempts 已领取次数
     *  @param attemptToken 当次有效领取标识
     *  @param expiresAt 草案有效期
     *  @param reason 状态原因
     */
    record Row(String id, long tenantId, long shopId, long ownerId, String analysisId, long skuId, String frozen,
               State state, int revision, Long approvedBy, Integer approvedVersion, int attempts, String attemptToken,
               Instant expiresAt, String reason) {}
}
