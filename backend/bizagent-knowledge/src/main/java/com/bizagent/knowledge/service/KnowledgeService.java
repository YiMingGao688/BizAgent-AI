package com.bizagent.knowledge.service;

import com.bizagent.common.error.InvalidRequestException;
import com.bizagent.common.telemetry.AiTelemetry;
import com.bizagent.common.telemetry.AiTraceScope;
import com.bizagent.iam.api.IamRequestAccess;
import com.bizagent.iam.api.IamSession;
import com.bizagent.iam.api.IamAuthority;
import com.bizagent.knowledge.api.KnowledgeQueries;
import com.bizagent.knowledge.mapper.KnowledgeIngestMapper.Batch;
import com.bizagent.knowledge.mapper.KnowledgeIngestMapper.Job;
import com.bizagent.knowledge.mapper.KnowledgeMapper;
import com.bizagent.knowledge.mapper.KnowledgeMapper.Document;
import com.bizagent.knowledge.mapper.KnowledgeMapper.Library;
import com.bizagent.knowledge.mapper.KnowledgeMapper.Version;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.CredentialsExpiredException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** 管理知识原件、持久化版本发布和按当前授权交付的向量检索。 */
@Service
@DependsOnDatabaseInitialization
@Profile("local & !demo & !prod & !production")
public class KnowledgeService implements KnowledgeQueries {
    private static final Logger LOG = LoggerFactory.getLogger(KnowledgeService.class);
    private static final TypeReference<List<List<Float>>> BATCH_VECTORS = new TypeReference<>() {};
    private static final Pattern REVIEW_REFERENCE = Pattern.compile("(?:BILL|TICKET)-[0-9]{8}-[0-9]{4,8}");
    private final KnowledgeMapper mapper;
    private final PdfObjects objects;
    private final EmbeddingVectors embeddings;
    private final MilvusVectors vectors;
    private final KnowledgeRetrieval retrieval;
    private final AiTelemetry telemetry;
    private final IamAuthority iam;
    private final KnowledgeIngestQueue queue;
    private final JsonMapper json;
    private final TransactionTemplate tx;
    private final ThreadPoolExecutor cleanup = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(8), Thread.ofPlatform().name("bizagent-knowledge-cleanup-", 0).factory());

    KnowledgeService(KnowledgeMapper mapper, PdfObjects objects, EmbeddingVectors embeddings,
                     MilvusVectors vectors, KnowledgeRetrieval retrieval, PlatformTransactionManager manager, AiTelemetry telemetry,
                     IamAuthority iam, KnowledgeIngestQueue queue, JsonMapper json) {
        this.mapper = mapper;
        this.objects = objects;
        this.embeddings = embeddings;
        this.vectors = vectors;
        this.retrieval = retrieval;
        this.telemetry = telemetry;
        this.iam = iam;
        this.queue = queue;
        this.json = json;
        this.tx = new TransactionTemplate(manager);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @PreDestroy
    void shutdown() {
        cleanup.shutdownNow();
    }

    /**
     * 从服务端会话确定真实租户和店铺，页面范围只参与匹配。
     *
     * @param access IAM 当前授权复核入口
     * @param tenant 页面预期租户
     * @param shop 页面预期店铺
     * @return 绑定当前账号的知识访问范围
     * @throws AccessDeniedException 角色缺少知识读取权限或范围已失效
     */
    public Scope bind(IamRequestAccess access, long tenant, long shop) {
        var current = access.current();
        current.requireShop(READ, tenant, shop);
        return new Scope(current, access);
    }

    /**
     * 查询所选租户下当前角色可访问的知识库。
     * @param scope 后端绑定的访问范围
     * @return 已核验的知识库列表
     * @throws AccessDeniedException 当前访问权限已失效
     */
    public List<Library> libraries(Scope scope) {
        var access = scope.current(false);
        var items = mapper.libraries(scope.tenant(), manager(access));
        scope.current(manager(access));
        return items;
    }

    /**
     * 管理员在本租户创建知识库，并设置角色可见范围。
     * @param scope 后端绑定的访问范围
     * @param name 1 至 80 字的知识库名称
     * @param adminOnly 是否限制为管理员可见
     * @return 新建知识库
     * @throws AccessDeniedException 缺少本租户知识管理权限
     * @throws InvalidRequestException 名称无效
     * @throws ResponseStatusException 同租户存在同名知识库
     */
    public Library create(Scope scope, String name, boolean adminOnly) {
        scope.current(true);
        var normalized = text(name, 80, "知识库名称应为 1 至 80 字。");
        try {
            var key = new KnowledgeMapper.Key();
            mapper.createLibrary(key, scope.tenant(), normalized, adminOnly);
            scope.current(true);
            return new Library(key.id, normalized, adminOnly);
        } catch (DuplicateKeyException duplicate) {
            throw conflict("当前租户已存在同名知识库。");
        }
    }

    /**
     * 管理员修改知识库可见性。原文与历史引用后续读取立即使用新范围。
     * @param scope 后端绑定的访问范围
     * @param id 当前租户的知识库编号
     * @param adminOnly 是否仅管理员可见
     * @return 修改后的知识库
     * @throws AccessDeniedException 缺少管理权限
     * @throws ResponseStatusException 知识库不在当前租户
     */
    public Library audience(Scope scope, long id, boolean adminOnly) {
        scope.current(true);
        if (mapper.setAudience(scope.tenant(), id, adminOnly) == 0) throw missing();
        return requireLibrary(scope.current(true), id);
    }

    /**
     * 查看当前有权查看的文档。普通读者只获得已发布版本。
     * @param scope 当前知识范围
     * @param library 目标知识库
     * @return 文档摘要及可见版本状态
     * @throws AccessDeniedException 当前权限已失效
     * @throws ResponseStatusException 知识库不在可见范围
     */
    public List<DocumentView> documents(Scope scope, long library) {
        var current = scope.current(false);
        requireLibrary(current, library);
        boolean manages = manager(current);
        var docs = mapper.documents(scope.tenant(), library, manages).stream()
                .map(doc -> view(doc, manages)).toList();
        requireLibrary(scope.current(manages), library);
        return docs;
    }

    /**
     * 查看版本历史及当前生效版本。读者只可看到已生效版本。
     * @param scope 当前知识范围
     * @param id 目标文档
     * @return 文档详情及可公开入库阶段
     * @throws AccessDeniedException 当前权限已失效
     * @throws ResponseStatusException 文档或可见版本不存在
     */
    public DocumentView document(Scope scope, long id) {
        var current = scope.current(false);
        var doc = requireDocument(scope.tenant(), id);
        requireLibrary(current, doc.libraryId());
        if (doc.deletedAt() != null && !doc.cleanupPending()) throw missing();
        if (!manager(current) && (doc.deletedAt() != null || doc.activeVersionId() == null)) throw missing();
        var result = view(doc, manager(current));
        requireLibrary(scope.current(manager(current)), doc.libraryId());
        if (!manager(current) && mapper.visibleVersion(scope.tenant(), false, doc.activeVersionId()) == null) throw missing();
        return result;
    }

    /**
     * 保存 PDF 原件并启动入库。新版本就绪前原已发布版本保持有效。
     * @param scope 当前管理员授权范围
     * @param library 当前租户的目标知识库
     * @param existing 提供时为该文档上传新版本，空表示新文档
     * @param name 客户端提供的文件显示名，存储键由服务器生成
     * @param pdf 通过大小和 PDF 标记检查的原件内容
     * @param policy 是否显式登记为本租户的模拟补货制度
     * @return 文档与版本当前状态，可能仍有异步入库步骤
     * @throws AccessDeniedException 非管理员或范围在上传前变化
     * @throws InvalidRequestException 文件名、类型或大小不符合规则
     * @throws ResponseStatusException 已有同名文档、同规则文档或活跃候选版本
     */
    public DocumentView upload(Scope scope, long library, Long existing, String name, byte[] pdf, boolean policy) {
        requireLibrary(scope.current(true), library);
        String display = text(name, 160, "PDF 文件名应为 1 至 160 字。");
        if (display.contains("/") || display.contains("\\") || display.codePoints().anyMatch(Character::isISOControl)
                || !display.toLowerCase(java.util.Locale.ROOT).endsWith(".pdf")
                || pdf.length < 5 || pdf.length > PdfText.MAX_BYTES
                || pdf[0] != '%' || pdf[1] != 'P' || pdf[2] != 'D' || pdf[3] != 'F' || pdf[4] != '-') {
            throw new InvalidRequestException("仅接受不超过 10 MiB 的 PDF 文件。");
        }
        Reservation reservation;
        try {
            reservation = tx.execute(status -> reserve(scope, library, existing, display, hash(pdf), policy));
        } catch (DuplicateKeyException duplicate) {
            throw conflict("同名文档或当前租户的补货制度已存在，请上传新版本。");
        }
        var version = Objects.requireNonNull(reservation).version();
        if (reservation.write()) {
            try {
                scope.current(true);
                objects.put(version.objectKey(), pdf);
                enqueueUploaded(scope, version);
            } catch (KnowledgeUnavailable unavailable) {
                fail(version.id(), unavailable.getMessage());
            } catch (AccessDeniedException | CredentialsExpiredException revoked) {
                fail(version.id(), "DENIED");
                throw revoked;
            }
        }
        return document(scope, version.documentId());
    }

    /**
     * 以原件和稳定版本键恢复最近失败版本，复用已返回的批次。
     * 存在未知付费结果时，需要管理员凭外部核对依据显式受理，核对审计与任务同事务提交。
     * @param scope 当前管理员授权范围
     * @param id 目标文档
     * @param versionId 管理员选择的失败版本
     * @param providerReference 本地账单或工单核对编号，如 BILL-20261201-0001，普通重试传空
     * @return 重新受理后的文档状态
     * @throws AccessDeniedException 管理权限已经失效
     * @throws ResponseStatusException 文档不存在，或版本不符合重新解析条件
     * @throws InvalidRequestException 核对编号格式不合法
     */
    public DocumentView retry(Scope scope, long id, long versionId, String providerReference) {
        String reference = validateReviewReference(providerReference);
        var accepted = tx.execute(status -> {
            var doc = lockDocument(scope, id);
            var latest = mapper.versions(doc.id()).getFirst();
            if (latest.id() != versionId || !"FAILED".equals(latest.status())) {
                throw conflict("只可重新解析最近失败的版本。");
            }
            if (reference == null) {
                ensureRetryAllowed(latest.id());
            } else {
                if (!latest.paidHold() || !Objects.equals(latest.vectorSpace(), embeddings.space())) {
                    throw conflict("该版本无需核对，或当前配置未使用原向量空间。");
                }
                var actor = scope.current(true);
                iam.lockActionGrant(actor.userId(), scope.tenant(), actor.shop().id(), MANAGE);
            }
            return authorizeQueue(scope, latest.id(), reference);
        });
        recordAcceptance(Objects.requireNonNull(accepted));
        if (reference != null) telemetry.stage(KnowledgeIngestQueue.trace(accepted),
                "INGEST_PAID_REVIEW", null, accepted.acceptedAt(), "CONFIRMED", null);
        return document(scope, id);
    }

    /** 写审计前只接受账单或工单业务前缀、八位日期和数字流水号。 */
    private String validateReviewReference(String reference) {
        if (reference == null) return null;
        if (!REVIEW_REFERENCE.matcher(reference).matches()) {
            throw new InvalidRequestException("请输入账单或工单核对编号，格式如 BILL-20261201-0001 或 TICKET-20261201-0001。");
        }
        return reference;
    }

    /**
     * 立即撤销文档有效版本，然后异步清理已登记的原件和向量。
     * @param scope 当前管理员范围
     * @param id 目标文档
     * @throws AccessDeniedException 当前知识管理权限失效
     * @throws ResponseStatusException 文档不存在或正在入库
     */
    public void delete(Scope scope, long id) {
        var versions = tx.execute(status -> {
            scope.current(true);
            var doc = mapper.lock(scope.tenant(), id);
            if (doc == null) throw missing();
            var candidates = mapper.versions(id);
            if (candidates.stream().anyMatch(this::processing)) throw conflict("文档正在入库，完成后可删除。");
            if (doc.deletedAt() != null && !doc.cleanupPending()) return List.<Version>of();
            mapper.deleteDocument(scope.tenant(), id);
            return candidates;
        });
        if (versions == null || versions.isEmpty()) return;
        try {
            cleanup.execute(() -> cleanup(scope.tenant(), id, versions));
        } catch (RejectedExecutionException busy) {
            // 逻辑删除已生效。保留待清理状态供管理员重试。
        }
    }

    /**
     * 打开当前发布 PDF，并可按引用验证具体物理版本及页码。
     * @param scope 当前可信访问范围
     * @param versionId 客户端请求的来源版本
     * @param chunkId 可选的应用引用编号
     * @return 已复核原件及文件名称
     * @throws ResponseStatusException 版本或引用已失效，或存储暂时不可用
     * @throws AccessDeniedException 当前知识权限失效
     */
    public PdfFile pdf(Scope scope, long versionId, String chunkId) {
        var current = scope.current(false);
        var version = mapper.visibleVersion(scope.tenant(), manager(current), versionId);
        if (version == null || chunkId != null && !belongs(versionId, current, chunkId)) throw missing();
        byte[] raw;
        try {
            raw = objects.read(version.objectKey());
            if (!version.checksum().equals(hash(raw))) throw new KnowledgeUnavailable("OBJECT_INVALID");
        } catch (KnowledgeUnavailable unavailable) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "文档原件暂时无法读取。");
        }
        current = scope.current(false);
        if (mapper.visibleVersion(scope.tenant(), manager(current), versionId) == null
                || chunkId != null && !belongs(versionId, current, chunkId)) throw missing();
        return new PdfFile(requireDocument(scope.tenant(), version.documentId()).name(), raw);
    }

    /**
     * 使用服务端配置的检索策略查询证据。普通知识中心保留原接口和引用结构。
     *
     * @param initial 已认证的租户与店铺
     * @param recheck 同一次请求或任务的当前权限复核
     * @param query 搜索问题
     * @param topK 返回 1 至 5 条匹配内容
     * @param library 可选的单库过滤
     * @return 带真实向量空间标签的匹配状态
     * @throws InvalidRequestException 搜索内容或 TopK 无效
     * @throws AccessDeniedException 发送搜索或交付时权限已撤销
     */
    @Override
    public Search search(IamSession initial, IamRequestAccess recheck, String query, int topK, Long library) {
        return searchWithContext(initial, recheck, query, topK, library, RewriteContext.NONE);
    }

    /** {@inheritDoc} */
    @Override
    public Search searchWithContext(IamSession initial, IamRequestAccess recheck, String query, int topK, Long library,
                                    RewriteContext context) {
        var result = find(new Scope(initial, recheck), library, query, topK, null, context, false).result();
        if (!result.notices().isEmpty()) LOG.info("知识检索策略状态 tenant={} strategy={} notices={}",
                initial.tenant().id(), result.strategy(), result.notices());
        return result;
    }

    /**
     * 只有当前店铺的知识管理员能选择策略、查看排名以及处理过程。
     * @param scope 已绑定的会话
     * @param library 调试用的单一获准知识库
     * @param query 检索原问
     * @param topK 返回条数，1 至 5
     * @param strategy 要实测的策略
     * @param topic 可选的模拟前文，仅用于调试检索，不构成业务权限
     * @return 调试过程及相同规则下交付的已校验引用
     * @throws AccessDeniedException 知识管理权限或选店变更
     * @throws InvalidRequestException 问题、策略或返回条数无效
     */
    public KnowledgeRetrieval.Debug debugSearch(Scope scope, long library, String query, int topK,
                                                KnowledgeRetrieval.Strategy strategy, String topic) {
        if (strategy == null) throw new InvalidRequestException("请选择检索策略。");
        String prior = topic == null || topic.isBlank() ? null : text(topic, 120, "补充上下文最多 120 字。");
        return find(scope, library, query, topK, strategy, new RewriteContext(null, null, prior, true), true);
    }

    /** 复用相同的参数、授权与最终引用验证。 */
    private KnowledgeRetrieval.Debug find(Scope scope, Long library, String query, int topK, KnowledgeRetrieval.Strategy strategy,
                                          RewriteContext context, boolean debug) {
        var current = scope.current(debug);
        if (library != null) requireLibrary(current, library);
        String question = text(query, 400, "检索问题应为 1 至 400 字。");
        if (topK < 1 || topK > 5) throw new InvalidRequestException("TopK 必须为 1 至 5。");
        var parent = AiTraceScope.current();
        var shop = current.requireShop(READ, null, null);
        if (parent != null && (parent.tenantId() != shop.tenantId() || parent.shopId() != shop.id())) {
            throw new AccessDeniedException("Trace scope changed");
        }
        var trace = parent == null ? AiTelemetry.Context.standalone(shop.tenantId(), shop.id()) : parent;
        Instant started = Instant.now();
        if (parent == null) telemetry.begin(trace, "RAG_DEBUG", started);
        String state = "FAILED";
        try (var binding = AiTraceScope.bind(trace)) {
            var result = retrieval.query(scope, library, question, topK, strategy, context, debug, telemetry);
            requireReferences(scope.current(debug), result.result().references().stream().map(Reference::chunkId).toList());
            state = result.result().status().name();
            return result;
        } catch (AccessDeniedException denied) {
            state = "DENIED";
            throw denied;
        } finally {
            telemetry.stage(trace, "RAG", debug ? "DEBUG" : "SEARCH", started, state, null);
            if (parent == null) telemetry.complete(trace, state, started);
        }
    }

    /**
     * 在管理员选中的库中回填最多 24 个已发布版本，无需再次解析或向量化。
     * @param scope 已绑定且持续复核的管理会话
     * @param library 当前选择的知识库
     * @return 已索引数量、剩余数量及可重试状态
     * @throws AccessDeniedException 管理角色或当前范围失效
     */
    public KeywordIndex rebuildKeywords(Scope scope, long library) {
        requireLibrary(scope.current(true), library);
        var indexed = Set.copyOf(mapper.keywordVersions(scope.tenant(), true, library));
        var pending = mapper.activeVersions(scope.tenant(), true, null, library).stream().filter(id -> !indexed.contains(id)).toList();
        int count = 0;
        String error = null;
        for (long version : pending.stream().limit(24).toList()) {
            try {
                if (indexPublished(scope, library, version)) count++;
            } catch (KnowledgeUnavailable unavailable) {
                error = unavailable.getMessage();
                break;
            }
        }
        scope.current(true);
        return new KeywordIndex(count, pending.size() - count, error);
    }

    /**
     * 在上下文、历史或 SSE 交付前查验引用当前有效及可见。
     * @param current 当前 IAM 授权视图
     * @param chunkIds 应用内部保存的已核验引用
     * @throws AccessDeniedException 任一引用已失效或用户已撤权
     */
    @Override
    public void requireReferences(IamSession current, Collection<String> chunkIds) {
        if (chunkIds.isEmpty()) return;
        var shop = current.requireShop(READ, null, null);
        boolean manages = manager(current);
        for (String id : chunkIds) {
            if (mapper.visibleChunk(shop.tenantId(), manages, id) == null) {
                throw new AccessDeniedException("Knowledge reference no longer visible");
            }
        }
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockReferences(IamSession current, Collection<String> chunkIds) {
        if (chunkIds.isEmpty()) return;
        var shop = current.requireShop(READ, null, null);
        boolean manages = manager(current);
        for (String id : chunkIds.stream().distinct().sorted().toList()) {
            if (mapper.lockVisibleChunk(shop.tenantId(), manages, id) == null) {
                throw new AccessDeniedException("Knowledge reference no longer visible");
            }
        }
    }

    /**
     * 新草案依赖当前制度版本及其存储可用性，检查时复用已校验的切片标识。
     * 审批和执行只复核 MySQL 领域政策，不调用这一提交前检查。
     *
     * @param current 发起者当前的店铺权限
     * @param chunkId 应用已核验的制度切片编号
     * @param policyCode 拟冻结的领域版本
     * @throws AccessDeniedException 制度已换版、失效或不再可见
     * @throws ResponseStatusException 原件或索引暂不可用
     */
    @Override
    public void requirePolicyEvidence(IamSession current, String chunkId, String policyCode) {
        var shop = current.requireShop(READ, null, null);
        boolean manages = manager(current);
        var hit = mapper.visibleChunk(shop.tenantId(), manages, chunkId);
        if (hit == null || !policyCode.equals(hit.policyCode())) throw new AccessDeniedException("Policy reference invalid");
        var version = mapper.visibleVersion(shop.tenantId(), manages, hit.versionId());
        if (version == null || !"READY".equals(version.status())) throw new AccessDeniedException("Policy reference invalid");
        try {
            vectors.requireCollection(version.vectorSpace());
            objects.requireReadable(version.objectKey());
        } catch (KnowledgeUnavailable unavailable) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "制度证据暂不可用，请稍后重试。");
        }
    }

    /** 事务内预留版本与原件键，之后的外部写入始终有可追溯的数据库记录。 */
    private Reservation reserve(Scope scope, long library, Long existing, String name, String checksum, boolean policy) {
        requireLibrary(scope.current(true), library);
        long id;
        var old = existing == null ? mapper.findByName(scope.tenant(), library, name) : requireDocument(scope.tenant(), existing);
        if (old == null) {
            var key = new KnowledgeMapper.Key();
            mapper.createDocument(key, scope.tenant(), library, name, policy ? REPLENISHMENT_POLICY : null);
            id = key.id;
        } else {
            id = old.id();
            var locked = lockDocument(scope, id);
            if (locked.libraryId() != library) throw missing();
        }
        var versions = mapper.versions(id);
        int number = 1;
        if (!versions.isEmpty()) {
            var newest = versions.getFirst();
            // 管理员显式升级向量空间时允许同一原件建立新版本，原发布版本在切换前保持可追溯。
            boolean spaceUpgrade = existing != null && "READY".equals(newest.status()) && embeddings.space() != null
                    && !Objects.equals(newest.vectorSpace(), embeddings.space());
            if (newest.checksum().equals(checksum) && !spaceUpgrade) {
                if ("FAILED".equals(newest.status())) {
                    ensureRetryAllowed(newest.id());
                    mapper.reopenUpload(newest.id());
                    mapper.reopenUploadTask(newest.id());
                    return new Reservation(newest, true);
                }
                return new Reservation(newest, false);
            }
            if (existing == null) throw conflict("同名文档已存在，请从详情上传新版本。");
            if (processing(newest)) throw conflict("上一候选版本正在入库。");
            number = newest.versionNo() + 1;
        }
        var key = new KnowledgeMapper.Key();
        String object = "tenant-" + scope.tenant() + "/document-" + id + "/" + UUID.randomUUID() + ".pdf";
        mapper.createVersion(key, id, number, object, checksum);
        mapper.createTask(key.id);
        return new Reservation(mapper.version(key.id), true);
    }

    /** 原件写入成功后，在同一事务提交任务与发送记录。外部 Broker 状态不影响此提交。 */
    private void enqueueUploaded(Scope scope, Version version) {
        var accepted = tx.execute(status -> {
            var doc = lockDocument(scope, version.documentId());
            if (mapper.versions(doc.id()).getFirst().id() != version.id()) throw conflict("该候选版本已经替换。");
            return authorizeQueue(scope, version.id(), null);
        });
        recordAcceptance(Objects.requireNonNull(accepted));
    }

    /** 保存后台执行所需的账号和范围。再次复核 HTTP Session，防止把新权限归给旧会话。 */
    private Job authorizeQueue(Scope scope, long id, String providerReference) {
        var actor = scope.current(true);
        int authVersion = iam.actionVersion(actor.userId(), scope.tenant(), actor.shop().id(), MANAGE);
        return queue.enqueue(id, scope.current(true), authVersion, providerReference);
    }

    /** 仅在接受事务提交后登记追踪。消费者也可凭持久任务重建同一追踪。 */
    private void recordAcceptance(Job job) {
        var trace = KnowledgeIngestQueue.trace(job);
        telemetry.begin(trace, KnowledgeIngestQueue.ORIGIN, job.acceptedAt());
        telemetry.stage(trace, "INGEST_ENQUEUE", null, job.acceptedAt(), "ACCEPTED", null);
    }

    /** 付费调用结果或中间索引状态需要核对时，普通重试和重复上传都不能重新触发计费。 */
    private void ensureRetryAllowed(long version) {
        if (queue.requiresPaidReview(version)) throw conflict("服务商调用需要核对，当前版本暂停重新入库。");
    }

    /**
     * 在持久化栅栏下解析、切片、向量化及发布。每次外部操作前用任务授权重新验证当前主体。
     * @param job 已经领取且含唯一租约令牌的可信任务
     * @return 只有成功发布或可靠记录下一状态后才允许确认原消息
     */
    boolean ingest(Job job) {
        long id = job.versionId();
        var trace = KnowledgeIngestQueue.trace(job);
        Instant started = Instant.now();
        try (var binding = AiTraceScope.bind(trace)) {
            var scope = backgroundScope(job);
            permittedCheckpoint(scope, job, "PARSING");
            var version = mapper.version(id);
            var doc = requireDocument(scope.tenant(), job.documentId());
            byte[] source = objects.read(version.objectKey());
            if (!version.checksum().equals(hash(source))) throw new KnowledgeUnavailable("OBJECT_INVALID");
            var parsed = PdfText.parse(source, doc.policyCode());
            String space = embeddings.space();
            if (space == null) throw new KnowledgeUnavailable("EMBEDDING_UNCONFIGURED");
            tx.executeWithoutResult(status -> {
                permittedCheckpoint(scope, job, "CHUNKING");
                mapper.clearChunks(id);
                for (int index = 0; index < parsed.slices().size(); index++) {
                    var slice = parsed.slices().get(index);
                    mapper.insertChunk(chunkId(id, index), id, slice.page(), slice.text(), slice.verifiedPolicy());
                }
            });
            permittedCheckpoint(scope, job, "INDEXING");
            // 先检查索引可用性，再领取模型额度，防止已知 Milvus 故障仍触发付费调用。
            vectors.prepareForIngest(space);
            permittedCheckpoint(scope, job, "INDEXING");
            vectors.clear(version.vectorSpace(), id);
            tx.executeWithoutResult(status -> {
                permittedCheckpoint(scope, job, "INDEXING");
                mapper.markVectorSpace(id, space);
            });
            for (int from = 0; from < parsed.slices().size(); from += EmbeddingVectors.BATCH) {
                permittedCheckpoint(scope, job, "EMBEDDING");
                int to = Math.min(parsed.slices().size(), from + EmbeddingVectors.BATCH);
                var texts = parsed.slices().subList(from, to).stream().map(PdfText.Slice::text).toList();
                var payload = embedBatch(scope, job, space, from, texts);
                permittedCheckpoint(scope, job, "INDEXING");
                var batch = new ArrayList<MilvusVectors.Row>();
                for (int index = from; index < to; index++) {
                    batch.add(new MilvusVectors.Row(chunkId(id, index), payload.get(index - from)));
                }
                vectors.upsert(space, scope.tenant(), doc.libraryId(), id, batch);
            }
            publish(scope, job, parsed, space);
            telemetry.stage(trace, "RAG_INGEST", "PDF", started, "OK", null);
            telemetry.complete(trace, "SUCCEEDED", job.acceptedAt());
            try {
                indexPublished(scope, doc.libraryId(), id);
            } catch (RuntimeException unavailable) {
                // 全文索引按现有回填机制处理，已发布的核心向量结果可安全确认。
                LOG.info("知识关键词索引待回填 versionId={}", id);
            }
            return true;
        } catch (KnowledgeIngestQueue.StaleIngest | DataAccessException leaseLost) {
            // 租约过期或无法落盘时保留消息，扫描器以栅栏和付费标记判断是否可以重跑。
            return false;
        } catch (PdfText.InvalidPdf | KnowledgeUnavailable failure) {
            return queue.failure(job, failure.getMessage());
        } catch (AccessDeniedException | CredentialsExpiredException revoked) {
            return queue.failure(job, "DENIED");
        } catch (RuntimeException failure) {
            LOG.warn("知识入库异常 versionId={} type={}", id, failure.getClass().getSimpleName());
            return queue.failure(job, "INGEST_FAILED");
        }
    }

    /** 已核验的供应商结果先与付费状态一起提交，再允许写外部索引。 */
    private List<List<Float>> embedBatch(Scope scope, Job job, String space, int offset, List<String> texts) {
        String checksum = hash(json.writeValueAsBytes(texts));
        var saved = queue.batch(job, offset);
        if (saved != null) {
            if (!space.equals(saved.vectorSpace()) || !checksum.equals(saved.inputSha256())) {
                throw new KnowledgeUnavailable("EMBEDDING_CHECKPOINT_MISMATCH");
            }
            return json.readValue(saved.vectorPayload(), BATCH_VECTORS);
        }
        var trace = KnowledgeIngestQueue.trace(job);
        Instant started = Instant.now();
        try {
            var vectors = embeddings.encode(texts, false, ignored -> {}, () -> {
                scope.current(true);
                queue.checkpoint(job, "EMBEDDING", true);
            });
            queue.saveBatch(job, offset, new Batch(space, checksum, json.writeValueAsString(vectors)));
            telemetry.stage(trace, "INGEST_EMBEDDING", space, started, "OK", null);
            return vectors;
        } catch (KnowledgeUnavailable failed) {
            // 明确的限流拒绝没有取得向量，此时该批可以按既有退避策略重试。
            if ("EMBEDDING_RATE_LIMITED".equals(failed.getMessage())) queue.checkpoint(job, "EMBEDDING", false);
            telemetry.stage(trace, "INGEST_EMBEDDING", space, started, "FAILED", failed.getMessage());
            throw failed;
        }
    }

    /** 只凭 MySQL 的受理方、账号版本及店铺恢复作用域，随后每个阶段仍查当前授权。 */
    private Scope backgroundScope(Job job) {
        var selected = new IamSession.Selection(job.tenantId(), job.requestShopId());
        IamRequestAccess recheck = () -> iam.current(job.requestUserId(), job.requestAuthVersion(), selected);
        var access = recheck.current();
        access.requireShop(MANAGE, job.tenantId(), job.requestShopId());
        return new Scope(access, recheck);
    }

    /** 补充租约与业务范围都有效才允许启动外部读写。过期消费者不能重新续租。 */
    private void permittedCheckpoint(Scope scope, Job job, String phase) {
        scope.current(true);
        queue.checkpoint(job, phase, null);
    }

    /** 落盘后再次检查仍有权限。并发换版时，旧索引由生效版本过滤。 */
    private boolean indexPublished(Scope scope, long library, long version) {
        scope.current(true);
        var chunks = mapper.visibleVersionChunks(scope.tenant(), true, version, library);
        if (chunks.isEmpty()) return false;
        vectors.indexKeywords(scope.tenant(), version, chunks);
        scope.current(true);
        mapper.markKeywordIndexed(version);
        return true;
    }

    /** 验证仍是当前候选后，以 MySQL 事务替换有效版本。旧向量保持不可见。 */
    private void publish(Scope scope, Job job, PdfText.Extracted parsed, String space) {
        tx.executeWithoutResult(status -> {
            var doc = lockDocument(scope, job.documentId());
            iam.lockActionGrant(job.requestUserId(), job.tenantId(), job.requestShopId(), MANAGE);
            long version = job.versionId();
            permittedCheckpoint(scope, job, "INDEXING");
            if (mapper.versions(doc.id()).getFirst().id() != version
                    || mapper.ready(version, space, parsed.pages(), parsed.slices().size()) != 1) {
                throw conflict("候选版本已失效。");
            }
            mapper.activate(scope.tenant(), doc.id(), version);
            if (doc.activeVersionId() != null) mapper.retire(doc.activeVersionId());
            queue.finish(job);
        });
    }

    /** 失败的版本保持不可检索，保留幂等重试所需的原件和向量空间定位。 */
    private void fail(long id, String code) {
        tx.executeWithoutResult(status -> {
            if (mapper.failVersion(id) == 1) mapper.failTask(id, code);
        });
        LOG.info("知识入库未完成 versionId={} code={}", id, code);
    }

    /** 外部删除可重复执行，只有全部成功才清除待清理标记。 */
    private void cleanup(long tenant, long document, List<Version> versions) {
        try {
            for (var version : versions) {
                vectors.clear(version.vectorSpace(), version.id());
                vectors.clear(MilvusVectors.KEYWORDS, version.id());
                objects.delete(version.objectKey());
                mapper.clearChunks(version.id());
                queue.discardBatches(version.id());
            }
            mapper.clearCleanup(tenant, document);
        } catch (KnowledgeUnavailable unavailable) {
            LOG.info("知识清理待重试 documentId={} code={}", document, unavailable.getMessage());
        }
    }

    /** 客户端数字只能缩小当前可见范围。 */
    private Library requireLibrary(IamSession current, long id) {
        var found = mapper.library(current.tenant().id(), id, manager(current));
        if (found == null) throw missing();
        return found;
    }

    private Document requireDocument(long tenant, long id) {
        var found = mapper.document(tenant, id);
        if (found == null) throw missing();
        return found;
    }

    /** 管理版本发布前锁定当前租户文档，拒绝已逻辑删除的目标。 */
    private Document lockDocument(Scope scope, long id) {
        scope.current(true);
        var found = mapper.lock(scope.tenant(), id);
        if (found == null || found.deletedAt() != null) throw missing();
        return found;
    }

    private boolean belongs(long version, IamSession current, String chunk) {
        var candidate = mapper.visibleChunk(current.tenant().id(), manager(current), chunk);
        return candidate != null && candidate.versionId() == version;
    }

    /** 过滤所有内部存储路径及原件摘要，读者只查看当前已发布版本。 */
    private DocumentView view(Document doc, boolean manager) {
        var visible = mapper.versions(doc.id()).stream()
                .filter(version -> manager || Objects.equals(doc.activeVersionId(), version.id()))
                .map(version -> new VersionView(version.id(), version.versionNo(), version.status(), version.stage(),
                        version.attempts(), version.pageCount(), version.chunkCount(), version.errorCode(),
                        version.vectorSpace(), version.createdAt(), manager ? version.traceId() : null,
                        manager ? version.retryAt() : null, manager ? version.deliveryError() : null,
                        manager && "FAILED".equals(version.status()) && !version.paidHold(),
                        manager && "FAILED".equals(version.status()) && version.paidHold())).toList();
        return new DocumentView(doc.id(), doc.libraryId(), doc.name(), doc.activeVersionId(), doc.policyCode() != null,
                doc.cleanupPending(), visible);
    }

    private boolean processing(Version version) {
        return "UPLOADING".equals(version.status()) || "PROCESSING".equals(version.status());
    }

    private boolean manager(IamSession access) { return access.permissions().contains(MANAGE); }
    private String chunkId(long version, int ordinal) { return version + "-" + (ordinal + 1); }

    private static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private String text(String input, int limit, String error) {
        String result = input == null ? "" : input.strip();
        if (result.isBlank() || result.codePointCount(0, result.length()) > limit) throw new InvalidRequestException(error);
        return result;
    }

    private ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "当前范围内没有可查看的知识内容。");
    }

    private ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    /** @param initial 绑定的服务端用户及店铺
     *  @param recheck IAM 的当前授权复核入口
     */
    public record Scope(IamSession initial, IamRequestAccess recheck) {
        long tenant() { return initial.tenant().id(); }

        /** 每次外部操作取当前授权和可信范围，浏览器提交的范围不能扩大权限。 */
        IamSession current(boolean manages) {
            var original = initial.requireShop(READ, null, null);
            var access = recheck.current();
            if (access.userId() != initial.userId()) throw new AccessDeniedException("Access denied");
            access.requireShop(READ, original.tenantId(), original.id());
            if (manages) access.requirePermission(MANAGE);
            return access;
        }
    }

    /** @param id 文档标识
     *  @param libraryId 归属知识库
     *  @param name 文档显示名称
     *  @param activeVersionId 可检索和打开原件的当前版本
     *  @param policyRegistered 是否登记为当前租户的模拟补货制度
     *  @param cleanupPending 已撤销但外部清理仍未完成
     *  @param versions 当前角色可见的版本详情
     */
    public record DocumentView(long id, long libraryId, String name, Long activeVersionId, boolean policyRegistered,
                               boolean cleanupPending, List<VersionView> versions) {}

    /** @param indexed 本次成功回填版本数
     *  @param remaining 本次开始时的待回填版本中尚未写入的数量
     *  @param errorCode 可重试的公开错误码
     */
    public record KeywordIndex(int indexed, int remaining, String errorCode) {}

    /** @param id 版本号的全局标识
     *  @param version 文档内版本序号
     *  @param status 当前版本状态
     *  @param stage 入库任务进度
     *  @param attempts 已领取的解析次数
     *  @param pages 已核验的 PDF 物理页数
     *  @param chunks 已成功入索引的切片数量
     *  @param error 公开失败原因码
     *  @param vectorSpace 入库所用向量空间
     *  @param createdAt 版本上传时间
     */
    public record VersionView(long id, int version, String status, String stage, int attempts, Integer pages,
                              Integer chunks, String error, String vectorSpace, Instant createdAt,
                              /* 本轮受理追踪号 */ String traceId,
                              /* 业务重试开始时间 */ Instant retryAt,
                              /* Broker 转发失败固定原因 */ String deliveryError,
                              /* 可安全发起普通人工重试 */ boolean retryAllowed,
                              /* 当前管理员可登记已核对的付费依据 */ boolean paidReviewRequired) {}

    /** @param name 可信文件显示名称
     *  @param bytes 当前核验通过的 PDF 原件
     */
    public record PdfFile(String name, byte[] bytes) {}
    private record Reservation(Version version, boolean write) {}
}
