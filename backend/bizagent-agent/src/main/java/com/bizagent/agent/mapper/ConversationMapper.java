package com.bizagent.agent.mapper;

import com.bizagent.agent.dto.ConversationViews.Conversation;
import com.bizagent.agent.dto.ConversationViews.TaskStatus;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.Instant;
import java.util.List;

/** 只维护智能体会话与任务表，所有用户查询从服务端范围过滤。 */
public interface ConversationMapper {
    String OWNER = "c.user_id=#{owner.userId} AND c.tenant_id=#{owner.tenantId} AND c.shop_id=#{owner.shopId}";
    int HISTORY_PAGE_SIZE = 40;
    String TASK_VIEW = """
            SELECT t.id, t.conversation_id, t.status, t.model_mode, t.model_name, t.inventory_scope,
                   t.tool_steps, t.error_code, t.started_at, q.body AS question, a.body AS answer,t.requested_model
            FROM agent_task t JOIN agent_conversation c ON c.id=t.conversation_id
            JOIN agent_message q ON q.task_id=t.id AND q.role='USER'
            LEFT JOIN agent_message a ON a.task_id=t.id AND a.role='ASSISTANT'
            """;

    /** @param userId 当前可信用户
     *  @param tenantId 当前可信租户
     *  @param shopId 当前可信店铺
     */
    record Owner(long userId, long tenantId, long shopId) {}

    /** @param id 任务 ID
     *  @param conversationId 所属会话
     *  @param status 已持久化的任务状态
     *  @param modelMode 启动时的模型模式
     *  @param modelName 启动时的模型标识
     *  @param inventoryScope 本轮工具集中是否含库存权限
     *  @param toolSteps 有序公开工具状态 JSON
     *  @param errorCode 公开失败类型
     *  @param startedAt 运行开始时间
     *  @param question 用户消息
     *  @param answer 仅由核验通过的助手结果填充
     *  @param requestedModel 受理时保存的手动模型键
     */
    record TaskRow(String id, String conversationId, TaskStatus status, String modelMode, String modelName,
                   boolean inventoryScope, String toolSteps, String errorCode, Instant startedAt,
                   String question, String answer, String requestedModel) {}

    @Select("SELECT c.id, c.title, c.updated_at FROM agent_conversation c WHERE " + OWNER
            + " ORDER BY c.updated_at DESC, c.id DESC LIMIT 40 OFFSET #{offset}")
    List<Conversation> list(@Param("owner") Owner owner, @Param("offset") int offset);

    @Select("SELECT c.id, c.title, c.updated_at FROM agent_conversation c WHERE c.id=#{id} AND " + OWNER)
    Conversation find(@Param("owner") Owner owner, @Param("id") String id);

    /** 与同会话的提交、删除串行，防止并行创建两个活跃任务。 */
    @Select("SELECT c.id, c.title, c.updated_at FROM agent_conversation c WHERE c.id=#{id} AND " + OWNER + " FOR UPDATE")
    Conversation lock(@Param("owner") Owner owner, @Param("id") String id);

    @Insert("""
            INSERT INTO agent_conversation (id,user_id,tenant_id,shop_id,title)
            VALUES (#{id},#{owner.userId},#{owner.tenantId},#{owner.shopId},#{title})
            """)
    void create(@Param("owner") Owner owner, @Param("id") String id, @Param("title") String title);

    @Update("UPDATE agent_conversation c SET c.title=#{title}, c.updated_at=CURRENT_TIMESTAMP(6) WHERE c.id=#{id} AND " + OWNER)
    int rename(@Param("owner") Owner owner, @Param("id") String id, @Param("title") String title);

    @Update("UPDATE agent_conversation SET updated_at=CURRENT_TIMESTAMP(6) WHERE id=#{id}")
    void touch(@Param("id") String id);

    @Delete("DELETE c FROM agent_conversation c WHERE c.id=#{id} AND " + OWNER)
    void delete(@Param("owner") Owner owner, @Param("id") String id);

    @Select(TASK_VIEW + " WHERE t.id=#{id} AND " + OWNER)
    TaskRow task(@Param("owner") Owner owner, @Param("id") String id);

    /** 多读一条源记录判断下一页。失效知识引用在投影时隐藏，游标仍按已扫描记录推进。 */
    @Select(TASK_VIEW + " WHERE t.conversation_id=#{id} AND " + OWNER
            + " AND (t.inventory_scope=FALSE OR #{inventory}=TRUE) ORDER BY t.created_at DESC, t.id DESC LIMIT "
            + (HISTORY_PAGE_SIZE + 1) + " OFFSET #{offset}")
    List<TaskRow> history(@Param("owner") Owner owner, @Param("id") String id,
                          @Param("inventory") boolean inventory, @Param("offset") int offset);

    /** 按当前所有者读取同会话最近的成功问答。应用层逐条复核权限和知识引用。 */
    @Select(TASK_VIEW + " WHERE t.conversation_id=#{id} AND " + OWNER
            + " AND t.status='SUCCEEDED' ORDER BY t.created_at DESC, t.id DESC LIMIT #{limit}")
    List<TaskRow> recentAnswers(@Param("owner") Owner owner, @Param("id") String id, @Param("limit") int limit);

    @Select(TASK_VIEW + " WHERE t.conversation_id=#{id} AND t.client_request_id=#{key} AND " + OWNER)
    TaskRow submission(@Param("owner") Owner owner, @Param("id") String id, @Param("key") String key);

    @Select("SELECT id FROM agent_task WHERE conversation_id=#{id} AND status IN ('ACCEPTED','RUNNING') LIMIT 1 FOR UPDATE")
    String active(@Param("id") String id);

    @Insert("""
            INSERT INTO agent_task (id,conversation_id,client_request_id,status,model_mode,model_name,inventory_scope,tool_steps,requested_model)
            VALUES (#{id},#{conversationId},#{key},'ACCEPTED',#{mode},#{name},#{inventory},JSON_ARRAY(),#{requested})
            """)
    void submit(@Param("id") String id, @Param("conversationId") String conversationId, @Param("key") String key,
                @Param("mode") String mode, @Param("name") String name, @Param("inventory") boolean inventory,
                @Param("requested") String requested);

    @Insert("INSERT INTO agent_message (task_id,role,body) VALUES (#{id},#{role},#{body})")
    void message(@Param("id") String id, @Param("role") String role, @Param("body") String body);

    @Update("UPDATE agent_task SET status='RUNNING', started_at=CURRENT_TIMESTAMP(6) WHERE id=#{id} AND status='ACCEPTED'")
    int start(@Param("id") String id);

    /** 终态写入后冻结序号，进度只记录工具与执行阶段。 */
    @Update("""
            UPDATE agent_task SET tool_steps=JSON_ARRAY_APPEND(tool_steps, '$', CAST(#{step} AS JSON))
            WHERE id=#{id} AND status='RUNNING' AND JSON_LENGTH(tool_steps)<16
            """)
    int step(@Param("id") String id, @Param("step") String step);

    @Update("""
            UPDATE agent_task SET status=#{status}, error_code=#{error}, finished_at=CURRENT_TIMESTAMP(6)
            WHERE id=#{id} AND status IN ('ACCEPTED','RUNNING')
            """)
    int finish(@Param("id") String id, @Param("status") TaskStatus status, @Param("error") String error);

    /** 成功时回写实际提供最终响应的模型，失败重试仍以受理时的原模型意图去重。 */
    @Update("UPDATE agent_task SET model_mode=#{mode},model_name=#{name} WHERE id=#{id} AND status='SUCCEEDED'")
    void completedModel(@Param("id") String id, @Param("mode") String mode, @Param("name") String name);

    /** 单实例重启时归纳遗留任务为中断，保留之前的工具记录。 */
    @Update("""
            UPDATE agent_task SET status='INTERRUPTED', error_code='INTERRUPTED', finished_at=CURRENT_TIMESTAMP(6)
            WHERE status IN ('ACCEPTED','RUNNING')
            """)
    int interruptUnfinished();
}
