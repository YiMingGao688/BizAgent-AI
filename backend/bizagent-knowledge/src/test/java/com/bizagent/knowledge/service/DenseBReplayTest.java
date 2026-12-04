package com.bizagent.knowledge.service;

import com.bizagent.iam.api.IamSession;
import com.bizagent.knowledge.api.KnowledgeQueries;
import com.bizagent.knowledge.mapper.KnowledgeMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 将冻结实测 Top5 或独立 TEST_128 排名从嵌入边界注入生产检索服务。 */
@EnabledIfEnvironmentVariable(named = "BIZAGENT_DENSE_B_REPLAY", matches = ".+")
class DenseBReplayTest {
    private final JsonMapper json = new JsonMapper();

    @Test
    @SuppressWarnings("unchecked")
    void productionGatingReplaysFrozenCasesAndIndependentBlindInputs() throws Exception {
        var path = Path.of(System.getenv("BIZAGENT_DENSE_B_REPLAY"));
        var input = json.readTree(path.toFile());
        var fixtureEncoder = new EmbeddingVectors(new MockEnvironment()
                .withProperty("bizagent.knowledge.embedding.mode", "test"), json, null);
        var chunks = new LinkedHashMap<String, Chunk>();
        for (var row : input.path("evidence")) {
            var content = row.path("content").asString();
            var hit = new KnowledgeMapper.Hit(row.path("id").asString(), row.path("documentId").asLong(),
                    row.path("library").asLong(), row.path("document").asString(), row.path("versionId").asLong(),
                    row.path("version").asInt(), row.path("page").asInt(), content, null);
            chunks.put(hit.id(), new Chunk(row.path("tenant").asLong(), hit, strings(row.path("tokens")),
                    fixtureEncoder.encode(List.of(content), false).getFirst()));
        }
        assertEquals(66, chunks.size());

        var mapper = mock(KnowledgeMapper.class);
        var embeddings = mock(EmbeddingVectors.class);
        var vectors = mock(MilvusVectors.class);
        var reranker = mock(KnowledgeReranker.class);
        ObjectProvider<com.bizagent.knowledge.api.KnowledgeQueryRewriter> rewriter = mock(ObjectProvider.class);
        var rowData = new HashMap<String, JsonNode>();
        for (var row : input.path("records")) rowData.put(row.path("query").asString(), row);
        when(mapper.activeVersions(anyLong(), eq(true), nullable(String.class), isNull())).thenAnswer(call -> {
            long tenant = call.getArgument(0);
            return chunks.values().stream().filter(c -> c.tenant() == tenant).map(c -> c.hit().versionId()).distinct().toList();
        });
        when(mapper.keywordVersions(anyLong(), eq(true), isNull())).thenAnswer(call -> {
            long tenant = call.getArgument(0);
            return chunks.values().stream().filter(c -> c.tenant() == tenant).map(c -> c.hit().versionId()).distinct().toList();
        });
        when(mapper.visibleChunk(anyLong(), eq(true), anyString())).thenAnswer(call -> {
            long tenant = call.getArgument(0);
            Chunk chunk = chunks.get(call.getArgument(2));
            return chunk != null && chunk.tenant() == tenant ? chunk.hit() : null;
        });
        // Milvus 替身只读取本条已封存候选，B 版服务仍逐项走权限和相关性判断。
        var records = StreamSupport.stream(input.path("records").spliterator(), false).toList();
        var selected = new AtomicReference<JsonNode>();
        when(embeddings.space()).thenReturn(EmbeddingVectors.QWEN);
        when(embeddings.encode(anyList(), eq(true), any())).thenReturn(List.of(List.of(1f)));
        when(vectors.search(eq(EmbeddingVectors.QWEN), anyLong(), anyList(), anyList(), anyInt())).thenAnswer(call -> {
            var row = selected.get();
            if (row.has("dense")) return matches(row.path("dense"));
            var query = fixtureEncoder.encode(List.of(row.path("query").asString()), true).getFirst();
            long tenant = call.getArgument(1);
            int count = call.getArgument(4);
            return chunks.values().stream().filter(chunk -> chunk.tenant() == tenant)
                    .map(chunk -> new MilvusVectors.Match(chunk.hit().id(), cosine(query, chunk.testVector())))
                    .sorted(java.util.Comparator.comparingDouble(MilvusVectors.Match::score).reversed())
                    .limit(count).toList();
        });
        when(vectors.keywords(anyLong(), anyList(), anyString(), anyInt())).thenAnswer(call ->
                matches(selected.get().path("bm25")));
        var tokens = new HashMap<String, List<String>>();
        chunks.values().forEach(c -> tokens.put(c.hit().content(), c.tokens()));
        rowData.forEach((query, row) -> tokens.put(query, strings(row.path("tokens"))));
        when(vectors.keywordTokens(anyList())).thenAnswer(call -> {
            List<String> terms = call.getArgument(0);
            return terms.stream().map(text -> {
                assertTrue(tokens.containsKey(text), "未记录的分词请求");
                return tokens.get(text);
            }).toList();
        });

        var comparator = new KnowledgeRetrieval(mapper, embeddings, vectors, reranker, rewriter,
                new MockEnvironment().withProperty("bizagent.knowledge.search.dense-evidence", "false"));
        var candidate = new KnowledgeRetrieval(mapper, embeddings, vectors, reranker, rewriter, new MockEnvironment());
        List<Map<String, Object>> results = new ArrayList<>();
        for (var row : records) {
            selected.set(row);
            long tenant = row.path("tenant").asLong();
            var access = actor(tenant);
            var scope = new KnowledgeService.Scope(access, () -> access);
            String query = row.path("query").asString();
            var before = query(comparator, scope, query);
            var after = query(candidate, scope, query);
            assertEquals("DENSE", after.strategy());
            for (var ref : after.references()) assertEquals(tenant, chunks.get(ref.chunkId()).tenant());
            results.add(Map.of("id", row.path("id").asString(), "suite", row.path("suite").asString(),
                    "category", row.path("category").asString(), "expected", strings(row.path("labels")),
                    "before", labels(before), "after", labels(after), "notices", after.notices()));
        }
        verifyNoInteractions(reranker, rewriter);
        Files.writeString(path.resolveSibling("rag-java-results.json"), json.writerWithDefaultPrettyPrinter()
                .writeValueAsString(Map.of("source", "KnowledgeRetrieval.query", "rows", results,
                        "frozenSha256", input.path("frozenSha256"), "blindSha256", input.path("blindSha256"),
                        "originalScoresSha256", input.path("originalScoresSha256"), "paid", 0)));
    }

    /** 只供新盲测的本地代理，按向量长度归一化以复现 Milvus COSINE 的口径。 */
    private float cosine(List<Float> query, List<Float> document) {
        assertEquals(128, query.size());
        assertEquals(128, document.size());
        double sum = 0;
        double queryNorm = 0;
        double documentNorm = 0;
        for (int i = 0; i < query.size(); i++) {
            double left = query.get(i);
            double right = document.get(i);
            sum += left * right;
            queryNorm += left * left;
            documentNorm += right * right;
        }
        return (float) (sum / Math.sqrt(queryNorm * documentNorm));
    }

    private IamSession actor(long id) {
        var tenant = new IamSession.Tenant(id, "CONTROLLED", "模拟企业");
        var shop = new IamSession.Shop(id * 10 + 1, id, "MAIN", "模拟店铺");
        return new IamSession(id, "test", "评估管理员", List.of(tenant), tenant, List.of(shop), shop, List.of(),
                Set.of(KnowledgeQueries.READ, KnowledgeQueries.MANAGE));
    }

    private KnowledgeQueries.Search query(KnowledgeRetrieval engine, KnowledgeService.Scope scope, String query) {
        return engine.query(scope, null, query, 5, KnowledgeRetrieval.Strategy.DENSE, KnowledgeQueries.RewriteContext.NONE, false).result();
    }

    private List<String> labels(KnowledgeQueries.Search result) {
        return result.references().stream().map(ref -> ref.documentName() + "/" + ref.version() + "/" + ref.page()).toList();
    }

    private List<String> strings(JsonNode list) {
        return StreamSupport.stream(list.spliterator(), false).map(JsonNode::asString).toList();
    }

    private List<MilvusVectors.Match> matches(JsonNode list) {
        return StreamSupport.stream(list.spliterator(), false).map(row ->
                new MilvusVectors.Match(row.path("id").asString(), (float) row.path("score").asDouble())).toList();
    }

    private record Chunk(long tenant, KnowledgeMapper.Hit hit, List<String> tokens, List<Float> testVector) {}
}
