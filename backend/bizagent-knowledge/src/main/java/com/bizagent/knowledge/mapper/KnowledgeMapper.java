package com.bizagent.knowledge.mapper;

import org.apache.ibatis.annotations.*;

import java.time.Instant;
import java.util.List;

/** MySQL 是有效版本、真实页码和授权范围的权威来源。 */
public interface KnowledgeMapper {
    String DOC = "d.id,d.tenant_id,d.library_id,d.name,d.policy_code,d.active_version_id,d.deleted_at,d.cleanup_pending";
    String VER = """
            v.id,v.document_id,v.version_no,v.object_key,v.checksum,v.status,v.vector_space,
            v.page_count,v.chunk_count,v.created_at,t.stage,t.attempts,t.error_code,t.trace_id,t.paid_hold,
            IF(t.stage='RETRY_WAIT',o.available_at,NULL) AS retry_at,o.last_error AS delivery_error
            """;
    String VERSION_TASK = """
            FROM kb_version v JOIN kb_ingest_task t ON t.version_id=v.id
            LEFT JOIN kb_ingest_outbox o ON o.id=t.dispatch_id
            """;
    String VISIBLE = """
            WHERE d.tenant_id=#{tenant} AND (l.admin_only=0 OR #{manager}=1) AND d.deleted_at IS NULL
              AND d.active_version_id=v.id AND v.status='READY'
            """;

    /** @param id 知识库主键
     *  @param name 知识库名称
     *  @param adminOnly 该知识库是否仅供本租户管理员查看
     */
    record Library(long id, String name, boolean adminOnly) {}

    /** @param id 文档号
     *  @param tenantId 真实归属租户
     *  @param libraryId 所属知识库
     *  @param name 原件的可显示名称
     *  @param policyCode 本租户显式登记的模拟规则用途
     *  @param activeVersionId 当前发布版本
     *  @param deletedAt 逻辑删除时间
     *  @param cleanupPending 外部对象和向量仍待清理
     */
    record Document(long id, long tenantId, long libraryId, String name, String policyCode,
                    Long activeVersionId, Instant deletedAt, boolean cleanupPending) {}

    /** @param id 版本主键
     *  @param documentId 所属文档号
     *  @param versionNo 用户可辨识的版本序号
     *  @param objectKey 私有存储键
     *  @param checksum PDF 原件摘要
     *  @param status 该版本能否参与正常检索
     *  @param vectorSpace 索引使用的模型与维度空间
     *  @param pageCount 实际物理页数
     *  @param chunkCount 已持久化的切片数
     *  @param createdAt 版本创建时间
     *  @param stage 入库任务可展示阶段
     *  @param attempts 已领取次数
     *  @param errorCode 公开失败码
     *  @param traceId 当前人工受理的追踪号
     *  @param paidHold 是否需要核对已发出的模型请求
     *  @param retryAt 等待重试时下次允许发送的时间
     *  @param deliveryError 最近一次 Outbox 发送故障
     */
    record Version(long id, long documentId, int versionNo, String objectKey, String checksum, String status,
                   String vectorSpace, Integer pageCount, Integer chunkCount, Instant createdAt,
                   String stage, int attempts, String errorCode, String traceId, boolean paidHold, Instant retryAt,
                   String deliveryError) {}

    /** @param id 已核验的切片 ID
     *  @param documentId 当前文档主键
     *  @param libraryId 已授权知识库
     *  @param documentName 数据库中保存的文档名称
     *  @param versionId 片段来源版本
     *  @param versionNo 片段来源版本号
     *  @param page 经过解析核验的物理页号
     *  @param content 该页的只读文本
     *  @param policyCode 有效且已登记的结构化政策标识
     */
    record Hit(String id, long documentId, long libraryId, String documentName, long versionId, int versionNo,
               int page, String content, String policyCode) {}

    /** MyBatis 将 MySQL 生成的主键回填到该字段。 */
    final class Key {
        public Long id;
    }

    @Select("SELECT id,name,admin_only FROM kb_library WHERE tenant_id=#{tenant} AND (admin_only=0 OR #{manager}=1) ORDER BY id")
    List<Library> libraries(@Param("tenant") long tenant, @Param("manager") boolean manager);

    @Select("SELECT id,name,admin_only FROM kb_library WHERE tenant_id=#{tenant} AND id=#{id} AND (admin_only=0 OR #{manager}=1)")
    Library library(@Param("tenant") long tenant, @Param("id") long id, @Param("manager") boolean manager);

    @Insert("INSERT INTO kb_library(tenant_id,name,admin_only) VALUES(#{tenant},#{name},#{privileged})")
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    void createLibrary(@Param("key") Key key, @Param("tenant") long tenant,
                       @Param("name") String name, @Param("privileged") boolean privileged);

    @Update("UPDATE kb_library SET admin_only=#{privileged} WHERE tenant_id=#{tenant} AND id=#{id}")
    int setAudience(@Param("tenant") long tenant, @Param("id") long id, @Param("privileged") boolean privileged);

    @Select("SELECT " + DOC + """
             FROM kb_document d JOIN kb_library l ON l.id=d.library_id AND l.tenant_id=d.tenant_id
             WHERE d.tenant_id=#{tenant} AND d.library_id=#{library}
               AND ((d.deleted_at IS NULL AND ((l.admin_only=0 AND d.active_version_id IS NOT NULL) OR #{manager}=1))
                    OR (d.cleanup_pending=TRUE AND #{manager}=1))
             ORDER BY d.id DESC
            """)
    List<Document> documents(@Param("tenant") long tenant, @Param("library") long library,
                             @Param("manager") boolean manager);

    @Select("SELECT " + DOC + " FROM kb_document d WHERE d.tenant_id=#{tenant} AND d.id=#{id}")
    Document document(@Param("tenant") long tenant, @Param("id") long id);

    @Select("SELECT " + DOC + " FROM kb_document d WHERE d.tenant_id=#{tenant} AND d.library_id=#{library} AND d.current_name=#{name}")
    Document findByName(@Param("tenant") long tenant, @Param("library") long library, @Param("name") String name);

    /** 文档行锁串行化版本申请、重新解析、发布和删除。 */
    @Select("SELECT " + DOC + " FROM kb_document d WHERE d.tenant_id=#{tenant} AND d.id=#{id} FOR UPDATE")
    Document lock(@Param("tenant") long tenant, @Param("id") long id);

    @Insert("""
            INSERT INTO kb_document(tenant_id,library_id,name,policy_code) VALUES(#{tenant},#{library},#{name},#{policy})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    void createDocument(@Param("key") Key key, @Param("tenant") long tenant, @Param("library") long library,
                        @Param("name") String name, @Param("policy") String policy);

    @Update("""
            UPDATE kb_document SET deleted_at=COALESCE(deleted_at,CURRENT_TIMESTAMP(3)),active_version_id=NULL,
                policy_code=NULL,cleanup_pending=TRUE WHERE tenant_id=#{tenant} AND id=#{id}
            """)
    void deleteDocument(@Param("tenant") long tenant, @Param("id") long id);

    @Update("UPDATE kb_document SET cleanup_pending=FALSE WHERE tenant_id=#{tenant} AND id=#{id} AND deleted_at IS NOT NULL")
    void clearCleanup(@Param("tenant") long tenant, @Param("id") long id);

    @Select("SELECT " + VER + VERSION_TASK + """
             WHERE v.document_id=#{id}
             ORDER BY v.version_no DESC
            """)
    List<Version> versions(@Param("id") long documentId);

    @Select("SELECT " + VER + VERSION_TASK + " WHERE v.id=#{id}")
    Version version(@Param("id") long id);

    @Select("SELECT " + VER + VERSION_TASK + """
             JOIN kb_document d ON d.id=v.document_id
             JOIN kb_library l ON l.tenant_id=d.tenant_id AND l.id=d.library_id
            """ + VISIBLE + " AND v.id=#{id}")
    Version visibleVersion(@Param("tenant") long tenant, @Param("manager") boolean manager, @Param("id") long id);

    @Insert("""
            INSERT INTO kb_version(document_id,version_no,object_key,checksum,status)
            VALUES(#{doc},#{number},#{object},#{hash},'UPLOADING')
            """)
    @Options(useGeneratedKeys = true, keyProperty = "key.id")
    void createVersion(@Param("key") Key key, @Param("doc") long doc, @Param("number") int number,
                       @Param("object") String object, @Param("hash") String hash);

    @Insert("INSERT INTO kb_ingest_task(version_id,stage) VALUES (#{id},'UPLOADING')")
    void createTask(@Param("id") long id);

    @Update("UPDATE kb_version SET status='PROCESSING' WHERE id=#{id} AND status IN ('UPLOADING','FAILED')")
    int enqueueVersion(@Param("id") long id);

    @Update("UPDATE kb_version SET status='UPLOADING' WHERE id=#{id} AND status='FAILED'")
    void reopenUpload(@Param("id") long id);

    @Update("UPDATE kb_ingest_task SET stage='UPLOADING',error_code=NULL WHERE version_id=#{id}")
    void reopenUploadTask(@Param("id") long id);

    @Update("UPDATE kb_version SET status='FAILED' WHERE id=#{id} AND status IN ('UPLOADING','PROCESSING')")
    int failVersion(@Param("id") long id);

    @Update("UPDATE kb_ingest_task SET stage='FAILED',error_code=#{error} WHERE version_id=#{id}")
    void failTask(@Param("id") long id, @Param("error") String error);

    @Delete("DELETE FROM kb_chunk WHERE version_id=#{id}")
    void clearChunks(@Param("id") long id);

    @Insert("INSERT INTO kb_chunk(id,version_id,page_no,content,verified_policy) VALUES(#{id},#{version},#{page},#{text},#{verified})")
    void insertChunk(@Param("id") String id, @Param("version") long version, @Param("page") int page,
                     @Param("text") String text, @Param("verified") boolean verified);

    /** 记录可能存在向量的空间，失败重试和删除可定位并清理部分写入。 */
    @Update("UPDATE kb_version SET vector_space=#{space} WHERE id=#{id} AND status='PROCESSING'")
    void markVectorSpace(@Param("id") long id, @Param("space") String space);

    @Update("""
            UPDATE kb_version SET status='READY',vector_space=#{space},page_count=#{pages},chunk_count=#{chunks}
            WHERE id=#{id} AND status='PROCESSING'
            """)
    int ready(@Param("id") long id, @Param("space") String space, @Param("pages") int pages, @Param("chunks") int chunks);

    @Update("UPDATE kb_version SET status='RETIRED' WHERE id=#{id} AND status='READY'")
    void retire(@Param("id") long id);

    @Update("UPDATE kb_document SET active_version_id=#{version} WHERE tenant_id=#{tenant} AND id=#{id} AND deleted_at IS NULL")
    void activate(@Param("tenant") long tenant, @Param("id") long id, @Param("version") long version);

    @Select("""
            SELECT v.id FROM kb_version v JOIN kb_document d ON d.id=v.document_id
            JOIN kb_library l ON l.tenant_id=d.tenant_id AND l.id=d.library_id
            """ + VISIBLE + " AND (#{space} IS NULL OR v.vector_space=#{space}) AND (#{library} IS NULL OR d.library_id=#{library}) ORDER BY v.id")
    List<Long> activeVersions(@Param("tenant") long tenant, @Param("manager") boolean manager,
                              @Param("space") String space, @Param("library") Long library);

    /** 仅取当前授权范围内已完成 BM25 入库的生效版本。 */
    @Select("""
            SELECT v.id FROM kb_version v JOIN kb_document d ON d.id=v.document_id
            JOIN kb_library l ON l.tenant_id=d.tenant_id AND l.id=d.library_id
            """ + VISIBLE + " AND v.keyword_indexed=TRUE AND (#{library} IS NULL OR d.library_id=#{library}) ORDER BY v.id")
    List<Long> keywordVersions(@Param("tenant") long tenant, @Param("manager") boolean manager, @Param("library") Long library);

    /** 回填时再次核验版本及库范围，内容始终来自已发布的 MySQL 切片。 */
    @Select("""
            SELECT c.id,d.id AS document_id,d.library_id,d.name AS document_name,v.id AS version_id,
                   v.version_no,c.page_no AS page,c.content,IF(c.verified_policy,d.policy_code,NULL) AS policy_code
            FROM kb_chunk c JOIN kb_version v ON v.id=c.version_id
            JOIN kb_document d ON d.id=v.document_id
            JOIN kb_library l ON l.tenant_id=d.tenant_id AND l.id=d.library_id
            """ + VISIBLE + " AND v.id=#{version} AND (#{library} IS NULL OR d.library_id=#{library}) ORDER BY c.id")
    List<Hit> visibleVersionChunks(@Param("tenant") long tenant, @Param("manager") boolean manager,
                                   @Param("version") long version, @Param("library") Long library);

    /** 写全文集合成功后记进度。并发下线的版本无法恢复为可见。 */
    @Update("UPDATE kb_version SET keyword_indexed=TRUE WHERE id=#{id} AND status='READY'")
    void markKeywordIndexed(@Param("id") long id);

    /** Milvus 命中的 ID 只能在 MySQL 中按当前 ACL 匹配，返回内容不取自向量索引。 */
    @Select("""
            SELECT c.id,d.id AS document_id,d.library_id,d.name AS document_name,v.id AS version_id,
                   v.version_no,c.page_no AS page,c.content,IF(c.verified_policy,d.policy_code,NULL) AS policy_code
            FROM kb_chunk c JOIN kb_version v ON v.id=c.version_id
            JOIN kb_document d ON d.id=v.document_id
            JOIN kb_library l ON l.tenant_id=d.tenant_id AND l.id=d.library_id
            """ + VISIBLE + " AND c.id=#{id}")
    Hit visibleChunk(@Param("tenant") long tenant, @Param("manager") boolean manager, @Param("id") String id);

    /** 单事件交付时锁住 ACL、原发布指针及当前引用，直到事件写入响应出口。 */
    @Select("""
            SELECT c.id FROM kb_chunk c JOIN kb_version v ON v.id=c.version_id
            JOIN kb_document d ON d.id=v.document_id
            JOIN kb_library l ON l.tenant_id=d.tenant_id AND l.id=d.library_id
            """ + VISIBLE + " AND c.id=#{id} FOR SHARE")
    String lockVisibleChunk(@Param("tenant") long tenant, @Param("manager") boolean manager, @Param("id") String id);
}
