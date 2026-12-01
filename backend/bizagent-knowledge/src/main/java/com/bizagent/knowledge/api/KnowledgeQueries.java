package com.bizagent.knowledge.api;

import com.bizagent.iam.api.IamRequestAccess;
import com.bizagent.iam.api.IamSession;

import java.util.Collection;
import java.util.List;

/** 提供给智能体及检索页面的只读知识契约。管理和对象存储客户端留在知识模块内部。 */
public interface KnowledgeQueries {
    String READ = "knowledge:read";
    String MANAGE = "knowledge:manage";
    String REPLENISHMENT_POLICY = "BIZAGENT-REPLENISH-V1";

    /**
     * 在当前已授权知识库和有效版本内按服务端策略检索，再核验返回引用。
     *
     * @param initial 发起者的可信 IAM 视图
     * @param recheck 原 Session 当前授权入口
     * @param text 待向量化的检索文本
     * @param topK 最多返回的片段数
     * @param libraryId 页面可选的知识库过滤，不能扩大权限
     * @return 核验后的知识片段、证据不足或服务不可用状态
     * @throws org.springframework.security.access.AccessDeniedException 用户或范围失效
     */
    Search search(IamSession initial, IamRequestAccess recheck, String text, int topK, Long libraryId);

    /**
     * 接收来自已复核会话历史的补充上下文，供可选查询重写使用。仍由服务端确定检索范围。
     * @param initial 发起者的可信权限
     * @param recheck 执行及交付时重新读取权限的入口
     * @param text 原始检索文本
     * @param topK 最多返回的片段数
     * @param libraryId 可选的单库过滤
     * @param context 本轮补充上下文及是否还可进行一次改写
     * @return 已核验的证据及公开降级状态
     */
    default Search searchWithContext(IamSession initial, IamRequestAccess recheck, String text, int topK, Long libraryId,
                                     RewriteContext context) {
        return search(initial, recheck, text, topK, libraryId);
    }

    /**
     * 复核已缓存或历史引用的权限及当前发布版本。
     *
     * @param current 已重新核验的可信权限
     * @param chunkIds 应用保存的来源片段标识
     * @throws org.springframework.security.access.AccessDeniedException 任何引用不可见或不再有效
     */
    void requireReferences(IamSession current, Collection<String> chunkIds);

    /**
     * 在调用方的交付事务中持有当前引用、有效版本和知识库受众的权威行锁。
     * @param current 已经锁定所需 IAM 权限的当前用户
     * @param chunkIds 本轮交付所依赖的引用
     * @throws org.springframework.security.access.AccessDeniedException 任一引用已失效或不可见
     */
    void lockReferences(IamSession current, Collection<String> chunkIds);

    /**
     * 新草案提交前复核制度切片、当前发布版及可读原件。无需新的付费检索。
     *
     * @param current 发起人当前的可信店铺身份
     * @param chunkId 分析中已核验的制度切片
     * @param policyCode 草案冻结的领域政策版本
     * @throws org.springframework.security.access.AccessDeniedException 引用不再有效或超出范围
     * @throws org.springframework.web.server.ResponseStatusException 当前制度存储或索引不可用
     */
    void requirePolicyEvidence(IamSession current, String chunkId, String policyCode);

    enum Status { MATCHED, EMPTY, UNAVAILABLE }

    /** @param status 搜索是否取得已核验的片段
     *  @param vectorSpace 服务实际使用的向量空间
     *  @param references 通过二次授权的完整引用
     *  @param strategy 服务器使用的请求策略或历史未记录
     *  @param notices 降级、索引进度或改写状态的公开枚举码
     */
    record Search(Status status, String vectorSpace, List<Reference> references, String strategy, List<String> notices) {
        public Search(Status status, String vectorSpace, List<Reference> references) { this(status, vectorSpace, references, null, List.of()); }

        public Search { notices = notices == null ? List.of() : List.copyOf(notices); }
    }

    /** @param sku 原会话中仍获授权的唯一商品编码
     *  @param days 原会话中仍获授权的唯一日数
     *  @param topic 原会话中可继续用于查找的检索文本，作为不可信数据处理
     *  @param allowed 当前分析是否还允许一次可选重写
     */
    record RewriteContext(String sku, Integer days, String topic, boolean allowed) {
        public static final RewriteContext NONE = new RewriteContext(null, null, null, false);
    }

    /** @param chunkId 稳定的切片标识，可在当前权限下打开原件
     *  @param libraryId 所属知识库
     *  @param documentId 来源文档
     *  @param versionId 当前来源版本标识
     *  @param documentName 从数据库读取的文档显示名
     *  @param version 用户可见的文档版本号
     *  @param page 从 1 开始的实际 PDF 物理页
     *  @param excerpt 原件在该页抽取的只读文本
     *  @param score Milvus 的余弦相似度
     *  @param policyCode 与已登记模拟规则一致的结构化标记
     *  @param sources 该切片在本轮通过校验的召回来源
     */
    record Reference(String chunkId, long libraryId, long documentId, long versionId, String documentName,
                     int version, int page, String excerpt, float score, String policyCode, List<String> sources) {
        public Reference(String chunkId, long libraryId, long documentId, long versionId, String documentName,
                         int version, int page, String excerpt, float score, String policyCode) {
            this(chunkId, libraryId, documentId, versionId, documentName, version, page, excerpt, score, policyCode, List.of());
        }

        public Reference { sources = sources == null ? List.of() : List.copyOf(sources); }
    }
}
