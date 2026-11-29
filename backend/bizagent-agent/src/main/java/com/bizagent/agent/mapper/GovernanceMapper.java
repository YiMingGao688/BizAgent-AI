package com.bizagent.agent.mapper;

import com.bizagent.common.telemetry.AiTelemetry.Context;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** 模型预算和追踪使用独立表。管理查询始终按租户和当前店铺匹配。 */
public interface GovernanceMapper {
    @Insert("""
            INSERT INTO ai_trace(id,session_id,tenant_id,shop_id,origin,started_at)
            VALUES(#{c.traceId},#{c.sessionId},#{c.tenantId},#{c.shopId},#{origin},#{at})
            ON DUPLICATE KEY UPDATE id=id
            """)
    void begin(@Param("c") Context context, @Param("origin") String origin, @Param("at") Instant started);

    @Update("""
            UPDATE ai_trace SET state=#{state}, elapsed_ms=GREATEST(0,TIMESTAMPDIFF(MICROSECOND,started_at,NOW(6)) DIV 1000)
            WHERE id=#{c.traceId} AND tenant_id=#{c.tenantId} AND shop_id=#{c.shopId} AND state='RUNNING'
            """)
    int complete(@Param("c") Context context, @Param("state") String state);

    /** 会话运行重启后结束；持久入库追踪由其恢复流程继续完成。 */
    @Update("UPDATE ai_trace SET state='INTERRUPTED',elapsed_ms=GREATEST(0,TIMESTAMPDIFF(MICROSECOND,started_at,NOW(6)) DIV 1000) WHERE state='RUNNING' AND origin<>'INGEST_QUEUE'")
    void interrupt();

    @Insert("""
            INSERT INTO ai_trace_stage(trace_id,stage,label,started_at,elapsed_ms,state,reason,detail)
            SELECT id,#{stage},#{label},#{at},#{ms},#{state},#{reason},CAST(#{detail} AS JSON)
            FROM ai_trace WHERE id=#{c.traceId} AND tenant_id=#{c.tenantId} AND shop_id=#{c.shopId}
            """)
    int stage(@Param("c") Context context, @Param("stage") String stage, @Param("label") String label,
               @Param("at") Instant started, @Param("ms") long elapsed, @Param("state") String state,
               @Param("reason") String reason, @Param("detail") String detail);

    /** 该写语句取得租户独立锁。取得后查询剩余额度并预占，缩小并发预算穿透窗口。 */
    @Insert("INSERT INTO ai_budget_guard(tenant_id) VALUES(#{tenant}) ON DUPLICATE KEY UPDATE tenant_id=tenant_id")
    void lockBudget(@Param("tenant") long tenant);

    @Select("""
            SELECT COALESCE(SUM(IF(trace_id=#{c.traceId},charge_tokens,0)),0) AS task_tokens,
                   COALESCE(SUM(IF(session_id=#{c.sessionId},charge_tokens,0)),0) AS session_tokens,
                   COALESCE(SUM(IF(usage_day=#{day},charge_tokens,0)),0) AS tenant_tokens,
                   COALESCE(SUM(IF(trace_id=#{c.traceId} AND currency=#{currency},charge_cost,0)),0) AS task_cost,
                   COALESCE(SUM(IF(session_id=#{c.sessionId} AND currency=#{currency},charge_cost,0)),0) AS session_cost,
                   COALESCE(SUM(IF(usage_day=#{day} AND currency=#{currency},charge_cost,0)),0) AS tenant_cost
            FROM ai_model_usage WHERE tenant_id=#{c.tenantId} AND simulated=#{simulated}
              AND (session_id=#{c.sessionId} OR usage_day=#{day} OR trace_id=#{c.traceId})
            """)
    Charge charged(@Param("c") Context context, @Param("day") LocalDate day, @Param("currency") String currency,
                   @Param("simulated") boolean simulated);

    @Insert("""
            INSERT INTO ai_model_usage(trace_id,session_id,tenant_id,kind,provider_code,model_id,simulated,charge_tokens,
                charge_cost,currency,price_version,started_at,usage_day,status)
            VALUES(#{c.traceId},#{c.sessionId},#{c.tenantId},#{kind},#{provider},#{model},#{simulated},
                #{tokens},#{cost},#{currency},#{version},#{at},#{day},'RESERVED')
            """)
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    void reserve(@Param("key") Key key, @Param("c") Context context, @Param("kind") String kind,
                 @Param("provider") String provider, @Param("model") String model, @Param("simulated") boolean simulated,
                 @Param("tokens") int tokens, @Param("cost") BigDecimal cost, @Param("currency") String currency,
                 @Param("version") String version, @Param("at") Instant started, @Param("day") LocalDate day);

    @Update("""
            UPDATE ai_model_usage SET input_tokens=#{in},output_tokens=#{out},cached_tokens=#{cached},
                charge_tokens=#{charge},charge_cost=#{budgetCost},estimated_cost=#{estimate},elapsed_ms=#{ms},
                status=#{state},reason=#{reason} WHERE id=#{id} AND status='RESERVED'
            """)
    void settle(@Param("id") long id, @Param("in") Integer input, @Param("out") Integer output, @Param("cached") Integer cached,
                @Param("charge") long charge, @Param("budgetCost") BigDecimal budgetCost, @Param("estimate") BigDecimal estimate,
                @Param("ms") long elapsed, @Param("state") String state, @Param("reason") String reason);

    @Select("SELECT mode,model_key FROM ai_route_policy WHERE tenant_id=#{tenant}")
    Policy policy(@Param("tenant") long tenant);

    @Insert("""
            INSERT INTO ai_route_policy(tenant_id,mode,model_key) VALUES(#{tenant},#{mode},#{key})
            ON DUPLICATE KEY UPDATE mode=#{mode},model_key=#{key}
            """)
    void policySet(@Param("tenant") long tenant, @Param("mode") String mode, @Param("key") String key);

    @Select("""
            SELECT id,session_id,origin,state,started_at,elapsed_ms FROM ai_trace
            WHERE tenant_id=#{tenant} AND shop_id=#{shop} AND started_at>=#{after}
            ORDER BY started_at DESC,id DESC LIMIT 80
            """)
    List<TraceRow> recent(@Param("tenant") long tenant, @Param("shop") long shop, @Param("after") Instant after);

    @Select("""
            SELECT id,session_id,origin,state,started_at,elapsed_ms FROM ai_trace
            WHERE tenant_id=#{tenant} AND shop_id=#{shop} AND id=#{id}
            """)
    TraceRow visible(@Param("tenant") long tenant, @Param("shop") long shop, @Param("id") String id);

    @Select("""
            SELECT s.stage,s.label,s.started_at,s.elapsed_ms,s.state,s.reason,CAST(s.detail AS CHAR) AS detail
            FROM ai_trace_stage s JOIN ai_trace t ON t.id=s.trace_id
            WHERE t.tenant_id=#{tenant} AND t.shop_id=#{shop} AND t.id=#{id}
            ORDER BY s.started_at,s.id LIMIT 240
            """)
    List<StageRow> stages(@Param("tenant") long tenant, @Param("shop") long shop, @Param("id") String id);

    String USAGE = """
            SELECT u.kind,u.provider_code,u.model_id,u.simulated,u.input_tokens,u.output_tokens,u.cached_tokens,
                   u.estimated_cost,u.currency,u.price_version,u.started_at,u.usage_day,u.elapsed_ms,u.status,u.reason
            FROM ai_model_usage u JOIN ai_trace t ON t.id=u.trace_id
            WHERE t.tenant_id=#{tenant} AND t.shop_id=#{shop}
            """;

    @Select(USAGE + " AND t.id=#{id} ORDER BY u.id LIMIT 100")
    List<UsageRow> calls(@Param("tenant") long tenant, @Param("shop") long shop, @Param("id") String id);

    @Select(USAGE + " AND u.started_at>=#{after} AND u.simulated=#{simulated} AND u.status IN ('OK','FAILED','CANCELLED') ORDER BY u.id DESC LIMIT 10001")
    List<UsageRow> sample(@Param("tenant") long tenant, @Param("shop") long shop, @Param("after") Instant after,
                         @Param("simulated") boolean simulated);

    @Select("""
            SELECT COUNT(*) FROM ai_trace_stage s JOIN ai_trace t ON t.id=s.trace_id
            WHERE t.tenant_id=#{tenant} AND t.shop_id=#{shop} AND s.stage='FALLBACK' AND s.started_at>=#{after}
              AND EXISTS(SELECT 1 FROM ai_model_usage u WHERE u.trace_id=t.id AND u.kind='CHAT' AND u.simulated=#{simulated})
            """)
    long switches(@Param("tenant") long tenant, @Param("shop") long shop, @Param("after") Instant after,
                  @Param("simulated") boolean simulated);

    /** 用于 MyBatis 回填本次已预占的调用序号。 */
    final class Key { public Long id; }

    /** 当前任务、会话、租户日的预算占用，费用仅当前币种。 */
    record Charge(long taskTokens, long sessionTokens, long tenantTokens, BigDecimal taskCost, BigDecimal sessionCost, BigDecimal tenantCost) {}
    /** 仅包含已验证的执行策略和目录键。 */
    record Policy(String mode, String modelKey) {}
    /** 从授权追踪读取的应用终态摘要。 */
    record TraceRow(String id, String sessionId, String origin, String state, Instant startedAt, Long elapsedMs) {}
    /** 追踪阶段的白名单元数据，detail 只存路由候选。 */
    record StageRow(String stage, String label, Instant startedAt, long elapsedMs, String state, String reason, String detail) {}
    /** @param kind 对话、向量、改写或重排
     *  @param providerCode 实际供应商或可控模型
     *  @param modelId 实际调用模型
     *  @param simulated 本机测试标识
     *  @param inputTokens 供应商报告输入用量，缺失时为空
     *  @param outputTokens 报告输出用量，输入计价接口为零
     *  @param cachedTokens 已知缓存命中量，包含于输入
     *  @param estimatedCost 依据已知用量的费用估算，缺字段时为空
     *  @param currency 计价币种
     *  @param priceVersion 本次预占使用的计价版本
     *  @param startedAt 实际模型调用预占时刻
     *  @param usageDay 北京时间预算归属日
     *  @param elapsedMs 已完成的计量耗时
     *  @param status 结算状态或待结算标记
     *  @param reason 降级或失败的公开分类
     */
    record UsageRow(String kind, String providerCode, String modelId, boolean simulated, Integer inputTokens, Integer outputTokens,
                    Integer cachedTokens, BigDecimal estimatedCost, String currency, String priceVersion, Instant startedAt,
                    LocalDate usageDay, Long elapsedMs, String status, String reason) {}
}
