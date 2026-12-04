package com.bizagent.knowledge.service;

import com.bizagent.iam.api.IamSession;
import com.bizagent.knowledge.api.KnowledgeQueries;
import com.bizagent.knowledge.api.KnowledgeQueries.RewriteContext;
import com.bizagent.knowledge.mapper.KnowledgeMapper;
import com.bizagent.knowledge.service.KnowledgeRetrieval.Strategy;
import com.bizagent.knowledge.service.KnowledgeService.Scope;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.access.AccessDeniedException;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class KnowledgeRetrievalTest {
    private final KnowledgeMapper db = mock(KnowledgeMapper.class);
    private final EmbeddingVectors embeddings = mock(EmbeddingVectors.class);
    private final MilvusVectors milvus = mock(MilvusVectors.class);
    private final KnowledgeReranker reranker = mock(KnowledgeReranker.class);
    private final IamSession admin = actor(true);
    private final Scope scope = new Scope(admin, () -> admin);

    @Test
    void idsAndPeriodsCannotChangeInSupplementalQuery() {
        var prior = new RewriteContext("SKU-A", 7, "库存预警", true);
        assertEquals("那怎么办 退还资格", KnowledgeRetrieval.appendTerms("那怎么办", "退还资格", prior));
        assertEquals("它的库存 SKU-A", KnowledgeRetrieval.appendTerms("它的库存", "SKU-A", prior));
        assertNull(KnowledgeRetrieval.appendTerms("SKU-B 最近14天售后", "SKU-A 七天库存", prior));
        assertNull(KnowledgeRetrieval.appendTerms("SKU-A 最近14天售后", "SKU-A 7天库存", prior));
        assertNull(KnowledgeRetrieval.appendTerms("请查 KB-A01", "KB-A02 批准", prior));
        assertNull(KnowledgeRetrieval.appendTerms("请查流程", "<节点>", prior));
        assertTrue(MilvusVectors.analyzerText("ＳＫＵ－Ａ").contains("skua"));
    }

    @Test
    void exactIdentifiersDoNotMatchPrefixesAndSkuContextCanUseGeneralPolicy() {
        lookup();
        when(embeddings.space()).thenReturn(EmbeddingVectors.QWEN);
        when(milvus.search(anyString(), eq(1L), anyList(), anyList(), anyInt()))
                .thenReturn(List.of(match("one", .88f), match("two", .81f), match("retired", .77f)));
        when(db.visibleChunk(1L, true, "one")).thenReturn(textHit("one", 7, "单据 ABC-3001。"));
        when(db.visibleChunk(1L, true, "two")).thenReturn(textHit("two", 8, "单据 ABC-300，适用于同店商品。"));
        var service = engine();
        assertEquals(List.of("two"), denseResult(service, "请查：ＡＢＣ－３００").references().stream()
                .map(KnowledgeQueries.Reference::chunkId).toList());
        assertEquals(KnowledgeQueries.Status.EMPTY, denseResult(service, "核对 ABC-300 与 MISSING-789").status());
        assertEquals(KnowledgeQueries.Status.MATCHED, denseResult(service, "SKU-A 发货制度怎么执行？").status());
        verify(milvus, never()).keywords(anyLong(), anyList(), anyString(), anyInt());
    }

    @Test
    void weakDenseRequiresMaterialKeywordProofFromTheSameLiveVersion() {
        lookup();
        when(embeddings.space()).thenReturn(EmbeddingVectors.QWEN);
        when(milvus.search(anyString(), eq(1L), anyList(), anyList(), anyInt()))
                .thenReturn(List.of(match("one", .39f), match("retired", .38f)));
        var service = engine();
        when(milvus.keywords(eq(1L), anyList(), anyString(), anyInt()))
                .thenReturn(List.of(match("two", 12f), match("foreign", 11f), match("retired", 10f)));
        when(milvus.keywordTokens(anyList())).thenReturn(List.of(List.of("制度", "退还"), List.of("制度", "退还")));
        assertEquals(KnowledgeQueries.Status.EMPTY, denseResult(service, "退还制度怎么执行？").status());

        when(milvus.keywords(eq(1L), anyList(), anyString(), anyInt())).thenReturn(List.of(match("one", 4f)));
        when(milvus.keywordTokens(anyList())).thenReturn(List.of(List.of("制度", "退还"), List.of("制度", "收货")));
        assertEquals(KnowledgeQueries.Status.EMPTY, denseResult(service, "退还制度怎么执行？").status());
        when(milvus.keywordTokens(anyList())).thenReturn(List.of(List.of("制度", "退还"), List.of("制度", "退还")));
        var accepted = denseResult(service, "退还制度怎么执行？");
        assertEquals(List.of("DENSE"), accepted.references().getFirst().sources());
        assertEquals(.39f, accepted.references().getFirst().score());

        when(milvus.keywordTokens(anyList())).thenThrow(new KnowledgeUnavailable("KEYWORD_ANALYZER_FAILED"));
        assertTrue(denseResult(service, "退还制度怎么执行？").notices().contains("DENSE_EVIDENCE_INSUFFICIENT"));
        when(milvus.search(anyString(), eq(1L), anyList(), anyList(), anyInt())).thenReturn(List.of(match("one", .55f)));
        assertEquals(KnowledgeQueries.Status.MATCHED, denseResult(service, "换种说法询问相同规则").status());
        verifyNoInteractions(reranker);
    }

    @Test
    void ranksAreDeduplicatedAndOnlyAuthorizedVersionsReachRerank() {
        lookup();
        when(milvus.search(anyString(), eq(1L), anyList(), anyList(), anyInt()))
                .thenReturn(List.of(match("one", .81f), match("two", .72f), match("retired", .91f)));
        when(milvus.keywords(eq(1L), anyList(), anyString(), anyInt()))
                .thenReturn(List.of(match("two", 8f), match("two", 8f), match("foreign", 7f)));
        when(reranker.rerank(eq("审批规则"), anyList(), any()))
                .thenReturn(List.of(new KnowledgeReranker.Score(0, .90f), new KnowledgeReranker.Score(1, .12f)));
        var debug = engine().query(scope, 100L, "审批规则", 5, Strategy.HYBRID_RERANK, RewriteContext.NONE, true);
        assertEquals(List.of("two", "one"), debug.fusedRanks().stream().map(KnowledgeRetrieval.Rank::chunkId).toList());
        var delivered = debug.result().references().getFirst();
        assertEquals("two", delivered.chunkId());
        assertEquals(List.of("DENSE", "KEYWORD"), delivered.sources());
        assertEquals(1, debug.result().references().size());
        verify(reranker).rerank(eq("审批规则"), eq(List.of("规则.pdf\n正文 two", "规则.pdf\n正文 one")), any());
    }

    @Test
    void rerankAndDenseFailuresAreVisibleAndUnconfirmedLayoutCannotReachDelivery() {
        lookup();
        when(embeddings.encode(anyList(), eq(true), any())).thenThrow(new KnowledgeUnavailable("EMBEDDING_BUDGET_EXHAUSTED"));
        when(milvus.keywords(eq(1L), anyList(), anyString(), anyInt())).thenReturn(List.of(match("two", 4f)));
        when(reranker.rerank(anyString(), anyList(), any())).thenThrow(new KnowledgeUnavailable("RERANK_BUDGET_EXHAUSTED"));
        var result = engine().query(scope, 100L, "制度", 5, Strategy.HYBRID_RERANK, RewriteContext.NONE, true);
        assertTrue(result.rerankRanks().isEmpty());
        assertEquals("two", result.result().references().getFirst().chunkId());
        assertEquals(List.of("EMBEDDING_BUDGET_EXHAUSTED", "RERANK_BUDGET_EXHAUSTED"), result.result().notices());
    }

    @Test
    void allStagesLoseWithdrawnVersionsAndDebugRevocationStopsDelivery() {
        lookup();
        var active = new AtomicBoolean(true);
        when(db.activeVersions(eq(1L), eq(true), nullable(String.class), eq(100L)))
                .thenAnswer(call -> active.get() ? List.of(7L, 8L) : List.of());
        when(milvus.keywords(eq(1L), anyList(), anyString(), anyInt())).thenReturn(List.of(match("two", 6f)));
        when(reranker.rerank(anyString(), anyList(), any())).thenAnswer(call -> {
            active.set(false);
            return List.of(new KnowledgeReranker.Score(0, .9f));
        });
        var service = engine();
        var result = service.query(scope, 100L, "制度", 5, Strategy.HYBRID_RERANK, RewriteContext.NONE, true);
        assertEquals(KnowledgeQueries.Status.EMPTY, result.result().status());
        assertTrue(result.keywordRanks().isEmpty());
        assertTrue(result.rerankRanks().isEmpty());
        assertThrows(AccessDeniedException.class, () -> service.query(new Scope(admin, () -> actor(false)),
                100L, "制度", 5, Strategy.KEYWORD, RewriteContext.NONE, true));
    }

    @Test
    void expiredOrOffTopicRerankScoresDoNotForceEvidenceAndProviderIndicesAreValidated() {
        lookup();
        when(milvus.keywords(eq(1L), anyList(), anyString(), anyInt())).thenReturn(List.of(match("one", 4f)));
        when(reranker.rerank(anyString(), anyList(), any())).thenReturn(List.of(new KnowledgeReranker.Score(0, .12f)));
        var result = engine().query(scope, 100L, "制度", 5, Strategy.HYBRID_RERANK, RewriteContext.NONE, true);
        assertEquals(KnowledgeQueries.Status.EMPTY, result.result().status());
        assertTrue(result.result().notices().contains("RERANK_BELOW_THRESHOLD"));
        var json = new JsonMapper();
        var invalid = json.readTree("""
                [{"index":0,"relevance_score":0.9},{"index":0,"relevance_score":0.8}]
                """);
        assertThrows(KnowledgeUnavailable.class, () -> KnowledgeReranker.verifiedScores(invalid, 2));
        assertThrows(KnowledgeUnavailable.class, () -> KnowledgeReranker.verifiedScores(json.readTree("[{}]"), 1));
    }

    private static IamSession actor(boolean manages) {
        var tenant = new IamSession.Tenant(1, "ATLAS", "星河");
        var shop = new IamSession.Shop(11, 1, "MAIN", "旗舰店");
        return new IamSession(3, "fixture", "管理员", List.of(tenant), tenant, List.of(shop), shop, List.of(),
                manages ? Set.of(KnowledgeQueries.READ, KnowledgeQueries.MANAGE) : Set.of(KnowledgeQueries.READ));
    }

    private void lookup() {
        when(db.activeVersions(eq(1L), eq(true), nullable(String.class), eq(100L))).thenReturn(List.of(7L, 8L));
        when(db.keywordVersions(1L, true, 100L)).thenReturn(List.of(7L, 8L));
        when(embeddings.space()).thenReturn(EmbeddingVectors.TEST);
        when(embeddings.encode(anyList(), eq(true), any())).thenReturn(List.of(List.of(.1f)));
        when(db.visibleChunk(1L, true, "one")).thenReturn(hit("one", 7));
        when(db.visibleChunk(1L, true, "two")).thenReturn(hit("two", 8));
        when(db.visibleChunk(1L, true, "retired")).thenReturn(hit("retired", 6));
    }

    private static MilvusVectors.Match match(String key, float score) { return new MilvusVectors.Match(key, score); }
    private static KnowledgeMapper.Hit hit(String key, long version) {
        return textHit(key, version, "正文 " + key);
    }

    private static KnowledgeMapper.Hit textHit(String key, long version, String text) {
        return new KnowledgeMapper.Hit(key, 2, 100, "规则.pdf", version, 1, 2, text, null);
    }

    private KnowledgeQueries.Search denseResult(KnowledgeRetrieval service, String question) {
        return service.query(scope, 100L, question, 5, Strategy.DENSE, RewriteContext.NONE, false).result();
    }

    @SuppressWarnings("unchecked")
    private KnowledgeRetrieval engine() {
        return new KnowledgeRetrieval(db, embeddings, milvus, reranker, mock(ObjectProvider.class), new MockEnvironment());
    }
}
