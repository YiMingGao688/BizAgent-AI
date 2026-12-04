package com.bizagent.knowledge.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.bizagent.knowledge.mapper.KnowledgeMapper.Hit;
import io.milvus.common.clientenum.FunctionType;
import io.milvus.v2.client.ConnectConfig;
import io.milvus.v2.client.MilvusClientV2;
import io.milvus.v2.client.RetryConfig;
import io.milvus.v2.common.ConsistencyLevel;
import io.milvus.v2.common.DataType;
import io.milvus.v2.common.IndexParam;
import io.milvus.v2.service.collection.request.AddFieldReq;
import io.milvus.v2.service.collection.request.CreateCollectionReq;
import io.milvus.v2.service.collection.request.HasCollectionReq;
import io.milvus.v2.service.collection.request.LoadCollectionReq;
import io.milvus.v2.service.vector.request.DeleteReq;
import io.milvus.v2.service.vector.request.SearchReq;
import io.milvus.v2.service.vector.request.RunAnalyzerReq;
import io.milvus.v2.service.vector.request.UpsertReq;
import io.milvus.v2.service.vector.request.data.FloatVec;
import io.milvus.v2.service.vector.request.data.EmbeddedText;
import jakarta.annotation.PreDestroy;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.text.Normalizer;
import java.util.stream.Collectors;

/** 稠密向量与全文索引分开。引文文本、有效版本和授权始终以 MySQL 为准。 */
@Component
@Profile("local & !demo & !prod & !production")
final class MilvusVectors {
    static final String KEYWORDS = "BM25_ZH_V1";
    private final String url;
    private final String token;
    /** 同一 Milvus 实例上的索引命名空间，须与 MySQL 业务库一一对应。 */
    private final String database;
    private final Set<String> loaded = new HashSet<>();
    private MilvusClientV2 client;

    MilvusVectors(Environment env) {
        url = env.getProperty("bizagent.knowledge.milvus.url", "");
        token = env.getProperty("BIZAGENT_MILVUS_TOKEN", "");
        database = env.getProperty("bizagent.knowledge.milvus.database", "default");
    }

    /** 批次写入使用稳定切片 ID，检查服务端实际接收的条数。 */
    void upsert(String space, long tenant, long library, long version, List<Row> rows) {
        try {
            String collection = prepare(space);
            var data = rows.stream().map(row -> entity(tenant, library, version, row)).toList();
            var result = connect().upsert(UpsertReq.builder().collectionName(collection).data(data).build());
            if (result.getUpsertCnt() != rows.size()) throw new KnowledgeUnavailable("VECTOR_PARTIAL_WRITE");
        } catch (KnowledgeUnavailable problem) {
            throw problem;
        } catch (RuntimeException failed) {
            forgetLoad(space);
            throw new KnowledgeUnavailable("VECTOR_WRITE_FAILED");
        }
    }

    /** 同时预过滤真实租户和允许的有效版本集合，查询结果仅提供索引键及分数。 */
    List<Match> search(String space, long tenant, List<Long> versions, List<Float> vector, int limit) {
        return recall(space, tenant, versions, new FloatVec(vector), "embedding", IndexParam.MetricType.COSINE, limit);
    }

    /** 使用和入库相同的中文分析器。授权范围在向量服务内部先过滤。 */
    List<Match> keywords(long tenant, List<Long> versions, String query, int limit) {
        return recall(KEYWORDS, tenant, versions, new EmbeddedText(analyzerText(query)), "terms", IndexParam.MetricType.BM25, limit);
    }

    /** 对原问和已复核的极少量候选使用全文集合的同一分词器。无模型请求或索引写入。 */
    List<List<String>> keywordTokens(List<String> texts) {
        try {
            var result = connect().runAnalyzer(RunAnalyzerReq.builder().collectionName(collection(KEYWORDS))
                    .fieldName("body").databaseName(database).texts(texts.stream().map(MilvusVectors::analyzerText).toList())
                    .withDetail(false).build()).getResults();
            if (result.size() != texts.size()) throw new KnowledgeUnavailable("KEYWORD_ANALYZER_FAILED");
            return result.stream().map(row -> row.getTokens().stream().map(token -> token.getToken()).toList()).toList();
        } catch (RuntimeException unavailable) {
            throw new KnowledgeUnavailable("KEYWORD_ANALYZER_FAILED");
        }
    }

    private List<Match> recall(String space, long tenant, List<Long> versions,
                               io.milvus.v2.service.vector.request.data.BaseVector data,
                               String field, IndexParam.MetricType metric, int limit) {
        if (versions.isEmpty()) return List.of();
        try {
            if (KEYWORDS.equals(space)) requireCollection(space);
            String collection = prepare(space);
            String allowed = versions.stream().map(String::valueOf).collect(Collectors.joining(","));
            String filter = "tenant_id == " + tenant + " and version_id in [" + allowed + "]";
            var result = connect().search(SearchReq.builder().collectionName(collection).annsField(field)
                    .metricType(metric).data(List.of(data)).topK(limit)
                    .filter(filter).consistencyLevel(ConsistencyLevel.STRONG).build());
            if (result.getSearchResults().isEmpty()) return List.of();
            return result.getSearchResults().getFirst().stream()
                    .filter(item -> item.getId() instanceof String && item.getScore() != null
                            && Float.isFinite(item.getScore()))
                    .map(item -> new Match((String) item.getId(), item.getScore())).toList();
        } catch (KnowledgeUnavailable problem) {
            throw problem;
        } catch (RuntimeException failed) {
            forgetLoad(space);
            throw new KnowledgeUnavailable(KEYWORDS.equals(space) ? "KEYWORD_SEARCH_FAILED" : "VECTOR_SEARCH_FAILED");
        }
    }

    /** 用稳定主键回填同版本文本。全文列不作为交付内容，也不会用付费嵌入。 */
    void indexKeywords(long tenant, long version, List<Hit> chunks) {
        try {
            String name = prepare(KEYWORDS);
            for (int from = 0; from < chunks.size(); from += 32) {
                var batch = chunks.subList(from, Math.min(from + 32, chunks.size())).stream().map(hit -> {
                    var data = identity(tenant, hit.libraryId(), version, hit.id());
                    data.addProperty("body", analyzerText(hit.documentName() + " " + hit.content()));
                    return data;
                }).toList();
                if (connect().upsert(UpsertReq.builder().collectionName(name).data(batch).build()).getUpsertCnt() != batch.size()) {
                    throw new KnowledgeUnavailable("KEYWORD_PARTIAL_WRITE");
                }
            }
        } catch (RuntimeException unavailable) {
            forgetLoad(KEYWORDS);
            throw new KnowledgeUnavailable("KEYWORD_INDEX_FAILED");
        }
    }

    /** 统一全半角与大小写，并附加连字符编号的连续写法。中文切词由 Milvus 完成。 */
    static String analyzerText(String text) {
        String normalized = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        var codes = java.util.regex.Pattern.compile("[a-z0-9]+(?:[-_.][a-z0-9]+)+").matcher(normalized);
        var result = new StringBuilder(normalized);
        while (codes.find()) result.append(' ').append(codes.group().replaceAll("[-_.]", ""));
        return result.toString();
    }

    /** 对已发布向量空间做只读可用性检查，不创建索引或调用嵌入模型。 */
    void requireCollection(String space) {
        try {
            if (!connect().hasCollection(HasCollectionReq.builder().collectionName(collection(space)).build())) {
                throw new KnowledgeUnavailable("VECTOR_UNAVAILABLE");
            }
        } catch (RuntimeException unavailable) {
            throw new KnowledgeUnavailable("VECTOR_UNAVAILABLE");
        }
    }

    /** 写入方允许首次创建所选集合。先探测后领取嵌入额度，已有集合不可用时直接暂停。 */
    void prepareForIngest(String space) {
        try {
            if (!connect().hasCollection(HasCollectionReq.builder().collectionName(collection(space)).build())) {
                forgetLoad(space);
                prepare(space);
            }
        } catch (RuntimeException unavailable) {
            forgetLoad(space);
            throw new KnowledgeUnavailable("VECTOR_UNAVAILABLE");
        }
    }

    /** 只清理已授权版本的稳定主键。主键删除在索引恢复期间也无需从当前分片读取候选范围。 */
    void clear(String space, long version) {
        if (space == null) return;
        String collection = collection(space);
        try {
            var sdk = connect();
            if (sdk.hasCollection(HasCollectionReq.builder().collectionName(collection).build())) {
                var ids = java.util.stream.IntStream.rangeClosed(1, PdfText.MAX_CHUNKS)
                        .mapToObj(index -> (Object) (version + "-" + index)).toList();
                sdk.delete(DeleteReq.builder().collectionName(collection).ids(ids).build());
            }
        } catch (RuntimeException failed) {
            forgetLoad(space);
            throw new KnowledgeUnavailable("VECTOR_DELETE_FAILED");
        }
    }

    /** 延迟连接，Milvus 停机不影响传统经营工作台或应用启动。 */
    private synchronized MilvusClientV2 connect() {
        if (url.isBlank()) throw new KnowledgeUnavailable("VECTOR_UNCONFIGURED");
        if (client == null) {
            var config = ConnectConfig.builder().uri(url).dbName(database).connectTimeoutMs(5_000).rpcDeadlineMs(12_000);
            if (!token.isBlank()) config.token(token);
            client = new MilvusClientV2(config.build()).withRetry(RetryConfig.builder().maxRetryTimes(1).build());
        }
        return client;
    }

    /** FLAT 余弦集合保留原格式，BM25 使用服务端稀疏计算和中文分词。 */
    private synchronized String prepare(String space) {
        String collection = collection(space);
        if (loaded.contains(space)) return collection;
        var sdk = connect();
        if (!sdk.hasCollection(HasCollectionReq.builder().collectionName(collection).build())) {
            var schema = sdk.createSchema();
            schema.addField(AddFieldReq.builder().fieldName("chunk_id").dataType(DataType.VarChar)
                    .isPrimaryKey(true).autoID(false).maxLength(32).build());
            for (String key : List.of("tenant_id", "library_id", "version_id")) {
                schema.addField(AddFieldReq.builder().fieldName(key).dataType(DataType.Int64).build());
            }
            IndexParam index;
            if (KEYWORDS.equals(space)) {
                schema.addField(AddFieldReq.builder().fieldName("body").dataType(DataType.VarChar).maxLength(8192)
                        .enableAnalyzer(true).analyzerParams(Map.of("tokenizer", "jieba", "filter", List.of("lowercase"))).build());
                schema.addField(AddFieldReq.builder().fieldName("terms").dataType(DataType.SparseFloatVector).build());
                schema.addFunction(CreateCollectionReq.Function.builder().name("bm25_terms").functionType(FunctionType.BM25)
                        .inputFieldNames(List.of("body")).outputFieldNames(List.of("terms")).build());
                index = IndexParam.builder().fieldName("terms").indexType(IndexParam.IndexType.SPARSE_INVERTED_INDEX)
                        .metricType(IndexParam.MetricType.BM25).build();
            } else {
                schema.addField(AddFieldReq.builder().fieldName("embedding").dataType(DataType.FloatVector)
                        .dimension(EmbeddingVectors.dimensions(space)).build());
                index = IndexParam.builder().fieldName("embedding").indexType(IndexParam.IndexType.FLAT)
                        .metricType(IndexParam.MetricType.COSINE).build();
            }
            sdk.createCollection(CreateCollectionReq.builder().collectionName(collection).collectionSchema(schema)
                    .indexParams(List.of(index)).consistencyLevel(ConsistencyLevel.STRONG).build());
        }
        sdk.loadCollection(LoadCollectionReq.builder().collectionName(collection).sync(true).build());
        loaded.add(space);
        return collection;
    }

    private String collection(String space) {
        if (EmbeddingVectors.TEST.equals(space)) return "bizagent_kb_test_128";
        if (EmbeddingVectors.QWEN.equals(space)) return "bizagent_kb_qwen3_v4_1024";
        if (KEYWORDS.equals(space)) return "bizagent_kb_bm25_zh_v1";
        throw new KnowledgeUnavailable("VECTOR_SPACE_UNKNOWN");
    }

    /** 遇到连接或索引异常后让下一次请求重新确认集合加载状态。 */
    private synchronized void forgetLoad(String space) {
        loaded.remove(space);
    }

    /** 索引内容仅有结构化范围和检索向量，模型看不到索引执行能力。 */
    private JsonObject entity(long tenant, long library, long version, Row row) {
        var data = identity(tenant, library, version, row.id());
        var vector = new JsonArray(row.vector().size());
        row.vector().forEach(vector::add);
        data.add("embedding", vector);
        return data;
    }

    private JsonObject identity(long tenant, long library, long version, String id) {
        var data = new JsonObject();
        data.addProperty("chunk_id", id);
        data.addProperty("tenant_id", tenant);
        data.addProperty("library_id", library);
        data.addProperty("version_id", version);
        return data;
    }

    @PreDestroy
    void close() {
        if (client != null) client.close();
    }

    /** @param id 待写向量的稳定切片键
     *  @param vector 当前空间固定维度的浮点向量
     */
    record Row(String id, List<Float> vector) {}
    /** @param id Milvus 返回的切片键
     *  @param score 从当前 Milvus 召回通道取得的原始分数
     */
    record Match(String id, float score) {}
}
