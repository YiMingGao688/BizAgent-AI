package com.bizagent.knowledge.service;

import com.bizagent.common.telemetry.AiTelemetry;
import com.bizagent.common.telemetry.AiTraceScope;
import java.time.Instant;

import com.bizagent.iam.api.IamSession;
import com.bizagent.knowledge.api.KnowledgeQueries.Reference;
import com.bizagent.knowledge.api.KnowledgeQueries.RewriteContext;
import com.bizagent.knowledge.api.KnowledgeQueries.Search;
import com.bizagent.knowledge.api.KnowledgeQueries.Status;
import com.bizagent.knowledge.api.KnowledgeQueryRewriter;
import com.bizagent.knowledge.api.KnowledgeQueryRewriter.ModelCall;
import com.bizagent.knowledge.mapper.KnowledgeMapper;
import com.bizagent.knowledge.mapper.KnowledgeMapper.Hit;
import com.bizagent.knowledge.service.KnowledgeService.Scope;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static com.bizagent.knowledge.api.KnowledgeQueries.MANAGE;

/** 多路策略采用相同的 IAM/版本边界。模型只补充检索词或重排已有候选。 */
@Component
@Profile("local & !demo & !prod & !production")
public final class KnowledgeRetrieval {
    private static final int RRF_K = 60;
    private static final float REAL_DENSE_MIN = 0.35f;
    private static final float WEAK_DENSE_UPPER = 0.40f;
    private static final Pattern IDENTITIES = Pattern.compile("[a-zA-Z0-9][a-zA-Z0-9_.-]*");
    private static final Pattern PERIODS = Pattern.compile("[零〇一二两三四五六七八九十百]+(?:个工作日|个自然日|天|周|个月|月|日|年)|(?:本|上|下|今|昨|明|前)(?:天|周|月|年)");
    private final KnowledgeMapper mapper;
    private final EmbeddingVectors embeddings;
    private final MilvusVectors vectors;
    private final KnowledgeReranker reranker;
    private final ObjectProvider<KnowledgeQueryRewriter> rewriter;
    private final Strategy defaultStrategy;
    private final int candidates;
    private final int finalLimit;
    private final float keywordMin;
    private final float rerankMin;
    private final String rewriteMode;
    private final boolean denseEvidence;

    KnowledgeRetrieval(KnowledgeMapper mapper, EmbeddingVectors embeddings, MilvusVectors vectors,
                       KnowledgeReranker reranker, ObjectProvider<KnowledgeQueryRewriter> rewriter, Environment environment) {
        this.mapper = mapper;
        this.embeddings = embeddings;
        this.vectors = vectors;
        this.reranker = reranker;
        this.rewriter = rewriter;
        defaultStrategy = Strategy.valueOf(environment.getProperty("bizagent.knowledge.search.strategy", "DENSE").toUpperCase(Locale.ROOT));
        candidates = Math.clamp(environment.getProperty("bizagent.knowledge.search.candidates", Integer.class, 12), 5, 24);
        finalLimit = Math.clamp(environment.getProperty("bizagent.knowledge.search.top-k", Integer.class, 5), 1, 5);
        keywordMin = Math.clamp(environment.getProperty("bizagent.knowledge.search.keyword-min", Float.class, 3f), 0.01f, 50f);
        rerankMin = Math.clamp(environment.getProperty("bizagent.knowledge.rerank.min-score", Float.class, 0.55f), 0f, 1f);
        rewriteMode = environment.getProperty("bizagent.knowledge.rewrite.mode", "off");
        denseEvidence = environment.getProperty("bizagent.knowledge.search.dense-evidence", Boolean.class, true);
    }

    /** 单路及多路策略均可在管理页面独立实测。 */
    public enum Strategy {
        DENSE, KEYWORD, HYBRID, HYBRID_RERANK, REWRITE_HYBRID_RERANK;

        boolean dense() { return this != KEYWORD; }
        boolean keyword() { return this != DENSE; }
        boolean rerank() { return this == HYBRID_RERANK || this == REWRITE_HYBRID_RERANK; }
    }

    /**
     * 从已核验范围召回、筛选、融合及重排，返回经交付复核的引用。管理调试使用同一检索路径。
     * @param scope 经 IAM 绑定的会话
     * @param library 可选的当前知识库
     * @param question 校验长度后的原问
     * @param topK 本次请求的结果上限
     * @param requested 管理者指定的计划，空表示使用配置中的默认计划
     * @param context 安全补充上下文，是否启用改写由计划和分析次数共同决定
     * @param debug 是否要求管理权限并生成调试排名
     * @return 授权结果、执行状态、阶段排名、耗时和实际模型用量
     * @throws org.springframework.security.access.AccessDeniedException 当前范围或管理权限失效
     */
    public Debug query(Scope scope, Long library, String question, int topK, Strategy requested,
                       RewriteContext context, boolean debug) {
        return query(scope, library, question, topK, requested, context, debug, null);
    }

    /** 记录已授权检索的各阶段耗时和降级，不改变召回、融合或重排规则。 */
    Debug query(Scope scope, Long library, String question, int topK, Strategy requested,
                RewriteContext context, boolean debug, AiTelemetry telemetry) {
        long start = System.nanoTime();
        var strategy = requested == null ? defaultStrategy : requested;
        var run = new Run(scope, library, debug, strategy, telemetry);
        int limit = Math.min(topK, finalLimit);
        var recall = recall(run, question);
        String rewritten = null;
        if (strategy == Strategy.REWRITE_HYBRID_RERANK && context.allowed()
                && needsRewrite(question, context, recall, limit)) {
            long phase = System.nanoTime();
            scope.current(debug);
            rewritten = rewrite(run, question, context);
            run.timing("rewrite", phase);
            if (rewritten != null) {
                var alternative = recall(run, rewritten);
                recall = new Recall(extend(recall.dense(), alternative.dense()), extend(recall.keywords(), alternative.keywords()),
                        recall.available() || alternative.available());
            }
        }
        long fusionStarted = System.nanoTime();
        var fused = recall.fused();
        run.timing("fusion", fusionStarted);
        List<Candidate> reranked = List.of();
        var selected = fused;
        if (strategy.rerank() && !fused.isEmpty()) {
            long phase = System.nanoTime();
            var forModel = run.visible(fused).stream().limit(candidates).toList();
            if (!forModel.isEmpty()) {
                try {
                    String rankingQuery = rewritten == null ? question : rewritten;
                    var scores = reranker.rerank(rankingQuery, forModel.stream().map(KnowledgeRetrieval::documentText).toList(), run.usage::add);
                    reranked = scores.stream().map(score -> forModel.get(score.index()).withScore(score.value())).toList();
                    selected = reranked.stream().filter(hit -> hit.score() >= rerankMin).toList();
                    if (selected.isEmpty()) run.notices.add("RERANK_BELOW_THRESHOLD");
                } catch (KnowledgeUnavailable unavailable) {
                    run.notices.add(unavailable.getMessage());
                }
            }
            run.timing("rerank", phase);
        }
        boolean filter = strategy == Strategy.DENSE && denseEvidence && EmbeddingVectors.QWEN.equals(embeddings.space());
        var relevance = filter ? filterDense(run, question, selected, limit) : new DenseFilter(selected, List.of(), Set.of());
        var current = scope.current(debug);
        var finalHits = run.visible(relevance.candidates(), current).stream().limit(limit).toList();
        // 佐证和编号 coverage 都在最后一次 IAM/生效版本快照复核。被退役的关键词证据不能放行弱结果。
        if (filter && !deliverable(run, current, relevance, finalHits)) {
            finalHits = List.of();
            run.notices.add("DENSE_EVIDENCE_INSUFFICIENT");
        }
        var result = new Search(finalHits.isEmpty() ? (recall.available() ? Status.EMPTY : Status.UNAVAILABLE) : Status.MATCHED,
                strategy.dense() ? embeddings.space() : null, finalHits.stream().map(Candidate::reference).toList(),
                strategy.name(), List.copyOf(run.notices));
        var denseRanks = debug ? ranks(run.visible(recall.dense(), current)) : List.<Rank>of();
        var keywordRanks = debug ? ranks(run.visible(recall.keywords(), current)) : List.<Rank>of();
        var fusedRanks = debug ? ranks(run.visible(fused, current)) : List.<Rank>of();
        var rerankRanks = debug ? ranks(run.visible(reranked, current)) : List.<Rank>of();
        scope.current(debug);
        run.timing("total", start);
        return new Debug(result, question, rewritten, denseRanks, keywordRanks, fusedRanks, rerankRanks,
                Map.copyOf(run.latency), List.copyOf(run.usage));
    }

    /** 强语义候选保留原次序。明确编号只能由同轮已授权正文证明，弱召回才走本地 BM25。 */
    private DenseFilter filterDense(Run run, String question, List<Candidate> candidates, int limit) {
        if (candidates.isEmpty()) return new DenseFilter(List.of(), List.of(), Set.of());
        long start = System.nanoTime();
        var visible = run.visible(candidates);
        var codes = DenseRelevance.identifiers(question);
        try {
            if (!codes.isEmpty()) {
                var matching = visible.stream().filter(item -> !Collections.disjoint(codes,
                        DenseRelevance.identifiers(item.hit().content()))).toList();
                return new DenseFilter(matching, List.of(), codes);
            }
            if (visible.isEmpty() || visible.getFirst().score() >= WEAK_DENSE_UPPER) {
                return new DenseFilter(visible, List.of(), Set.of());
            }
            return new DenseFilter(visible, keywordProofs(run, question, limit), Set.of());
        } finally {
            run.timing("denseEvidence", start);
        }
    }

    /** 支持弱结果的关键词版本必须仍生效，并属于拟交付的稠密文档版本。 */
    private boolean deliverable(Run run, IamSession current, DenseFilter relevance, List<Candidate> hits) {
        if (!relevance.identifiers().isEmpty()) {
            return DenseRelevance.allIdentifiersSupported(relevance.identifiers(),
                    hits.stream().map(item -> item.hit().content()).toList());
        }
        if (hits.isEmpty() || hits.getFirst().score() >= WEAK_DENSE_UPPER) return true;
        if (relevance.proofs().isEmpty()) return false;
        var versions = hits.stream().map(item -> item.hit().versionId()).collect(Collectors.toSet());
        return run.visible(relevance.proofs(), current).stream().anyMatch(proof -> versions.contains(proof.hit().versionId()));
    }

    /** 同空间、同权限的少量 BM25 候选只用于证明相关性。使用 MySQL 正文，不把关键词切片加进答案。 */
    private List<Candidate> keywordProofs(Run run, String question, int limit) {
        try {
            var actor = run.scope.current(run.debug);
            var denseVersions = Set.copyOf(mapper.activeVersions(run.scope.tenant(), manager(actor), embeddings.space(), run.library));
            var indexed = mapper.keywordVersions(run.scope.tenant(), manager(actor), run.library).stream()
                    .filter(denseVersions::contains).toList();
            if (indexed.isEmpty()) {
                run.notices.add("KEYWORD_INDEX_PENDING");
                return List.of();
            }
            var matches = vectors.keywords(run.scope.tenant(), indexed, question, limit);
            var authorized = resolve(run, matches, indexed, Float.MIN_NORMAL, "KEYWORD");
            if (authorized.isEmpty()) return List.of();
            var inputs = new ArrayList<String>();
            inputs.add(question);
            authorized.forEach(hit -> inputs.add(hit.hit().content()));
            var tokens = vectors.keywordTokens(inputs);
            var terms = DenseRelevance.meaningfulTerms(tokens.getFirst());
            return java.util.stream.IntStream.range(0, authorized.size())
                    .filter(i -> !Collections.disjoint(terms, DenseRelevance.meaningfulTerms(tokens.get(i + 1))))
                    .mapToObj(authorized::get).toList();
        } catch (KnowledgeUnavailable unavailable) {
            run.notices.add(unavailable.getMessage());
            return List.of();
        }
    }

    /** 候选和相关性佐证都有单独的交付复核，关键词不改变 DENSE 的来源或分数。 */
    private record DenseFilter(List<Candidate> candidates, List<Candidate> proofs, Set<String> identifiers) {}

    /** 初次缺证据或短追问缺独立确认时才补充。两个通道首位一致的短问无需另付费改写。 */
    private static boolean needsRewrite(String question, RewriteContext context, Recall recall, int limit) {
        if (!recall.available()) return false;
        if (recall.fused().size() < Math.min(limit, 2)) return true;
        if (context.topic() == null || question.length() > 24 || IDENTITIES.matcher(question).find()) return false;
        return recall.dense().isEmpty() || recall.keywords().isEmpty()
                || !recall.dense().getFirst().hit().id().equals(recall.keywords().getFirst().hit().id());
    }

    /** 单路失败时仍尝试另一条；未发布或缺失索引的关键词版本有独立状态。 */
    private Recall recall(Run run, String question) {
        List<Candidate> dense = List.of();
        List<Candidate> keyword = List.of();
        boolean available = false;
        if (run.strategy.dense()) {
            long phase = System.nanoTime();
            try {
                var actor = run.scope.current(run.debug);
                String space = embeddings.space();
                if (space == null) throw new KnowledgeUnavailable("EMBEDDING_UNCONFIGURED");
                var allowed = mapper.activeVersions(run.scope.tenant(), manager(actor), space, run.library);
                if (!allowed.isEmpty()) {
                    long embeddingStarted = System.nanoTime();
                    var encoded = embeddings.encode(List.of(question), true, run.usage::add).getFirst();
                    run.timing("embedding", embeddingStarted);
                    actor = run.scope.current(run.debug);
                    allowed = mapper.activeVersions(run.scope.tenant(), manager(actor), space, run.library);
                    var matches = vectors.search(space, run.scope.tenant(), allowed, encoded, candidates);
                    dense = resolve(run, matches, allowed, EmbeddingVectors.TEST.equals(space) ? 0.38f : REAL_DENSE_MIN, "DENSE");
                }
                available = true;
            } catch (KnowledgeUnavailable unavailable) {
                run.notices.add(unavailable.getMessage());
            }
            run.timing("dense", phase);
        }
        if (run.strategy.keyword()) {
            long phase = System.nanoTime();
            try {
                var actor = run.scope.current(run.debug);
                var published = mapper.activeVersions(run.scope.tenant(), manager(actor), null, run.library);
                var indexed = mapper.keywordVersions(run.scope.tenant(), manager(actor), run.library);
                if (indexed.size() < published.size()) run.notices.add("KEYWORD_INDEX_PENDING");
                if (!indexed.isEmpty()) {
                    var matches = vectors.keywords(run.scope.tenant(), indexed, question, candidates);
                    keyword = resolve(run, matches, indexed, keywordMin, "KEYWORD");
                }
                available |= !indexed.isEmpty() || published.isEmpty();
            } catch (KnowledgeUnavailable unavailable) {
                run.notices.add(unavailable.getMessage());
            }
            run.timing("keyword", phase);
        }
        return new Recall(dense, keyword, available);
    }

    /** 召回结果必须既来自送入索引的版本集合，又能通过此刻的 MySQL 授权查询。 */
    private List<Candidate> resolve(Run run, List<MilvusVectors.Match> matches, List<Long> versions, float min, String source) {
        var actor = run.scope.current(run.debug);
        var allowed = new HashSet<>(versions);
        var seen = new HashSet<String>();
        var result = new ArrayList<Candidate>();
        for (var match : matches) {
            if (match.score() < min || !seen.add(match.id())) continue;
            var hit = mapper.visibleChunk(run.scope.tenant(), manager(actor), match.id());
            if (hit != null && allowed.contains(hit.versionId()) && (run.library == null || run.library == hit.libraryId())) {
                result.add(new Candidate(hit, match.score(), List.of(source)));
            }
        }
        return result;
    }

    /** 失败时保留原问和原结果。重写只追加经验证的检索词。 */
    private String rewrite(Run run, String original, RewriteContext context) {
        String terms;
        if ("context".equals(rewriteMode)) {
            terms = context.topic();
            run.notices.add("REWRITE_LOCAL_CONTEXT");
        } else if ("deepseek".equals(rewriteMode)) {
            var configured = rewriter.getIfAvailable();
            if (configured == null) {
                run.notices.add("REWRITE_UNCONFIGURED");
                return null;
            }
            var reply = configured.rewrite(original, context);
            if (reply.usage() != null) run.usage.add(reply.usage());
            if (reply.notice() != null) run.notices.add(reply.notice());
            terms = reply.terms();
        } else {
            run.notices.add("REWRITE_DISABLED");
            return null;
        }
        String expanded = appendTerms(original, terms, context);
        if (expanded == null && terms != null) run.notices.add("REWRITE_REJECTED");
        return expanded;
    }

    /** 比较原问中的编号、数量和周期。可信历史可补足缺省对象，已明确的条件不能被追加替代。 */
    static String appendTerms(String original, String terms, RewriteContext context) {
        if (terms == null) return null;
        terms = terms.strip();
        if (terms.isEmpty() || terms.codePointCount(0, terms.length()) > 120 || terms.matches("(?s).*[<>{}\r\n].*")
                || original.contains(terms) || original.length() + terms.length() + 1 > 520) return null;
        var identities = anchors(IDENTITIES, original);
        var periods = anchors(PERIODS, original);
        if (identities.isEmpty() && context.sku() != null) identities.addAll(anchors(IDENTITIES, context.sku()));
        if (periods.isEmpty() && !original.matches("(?s).*\\d+\\s*(?:个)?[天周月日年].*") && context.days() != null) {
            identities.add(context.days().toString());
        }
        return identities.containsAll(anchors(IDENTITIES, terms)) && periods.containsAll(anchors(PERIODS, terms))
                ? original + " " + terms : null;
    }

    private static Set<String> anchors(Pattern pattern, String text) {
        return pattern.matcher(text).results().map(result -> result.group().toLowerCase(Locale.ROOT))
                .collect(Collectors.toCollection(HashSet::new));
    }

    /** 同一召回来源内原问优先；重写只补充先前未召回的切片。 */
    private static List<Candidate> extend(List<Candidate> first, List<Candidate> alternative) {
        var merged = new LinkedHashMap<String, Candidate>();
        for (var item : first) merged.put(item.hit().id(), item);
        for (var item : alternative) merged.putIfAbsent(item.hit().id(), item);
        return List.copyOf(merged.values());
    }

    /** RRF 只比较名次。保留原始两路分数以便调试。 */
    private static List<Candidate> fuse(List<Candidate> dense, List<Candidate> keyword) {
        if (dense.isEmpty()) return keyword;
        if (keyword.isEmpty()) return dense;
        var byChunk = new LinkedHashMap<String, Candidate>();
        for (var channel : List.of(dense, keyword)) {
            for (int i = 0; i < channel.size(); i++) {
                var ranked = channel.get(i);
                var item = new Candidate(ranked.hit(), 1f / (RRF_K + 1 + i), ranked.sources());
                byChunk.merge(item.hit().id(), item, (left, right) -> new Candidate(left.hit(),
                        left.score() + right.score(), List.of(left.sources().getFirst(), right.sources().getFirst())));
            }
        }
        return byChunk.values().stream().sorted(Comparator.comparingDouble(Candidate::score).reversed()
                .thenComparing(item -> item.hit().id())).toList();
    }

    private static String documentText(Candidate hit) { return hit.hit().documentName() + "\n" + hit.hit().content(); }
    private static boolean manager(IamSession actor) { return actor.permissions().contains(MANAGE); }
    private static List<Rank> ranks(List<Candidate> candidates) {
        return java.util.stream.IntStream.range(0, candidates.size()).mapToObj(index -> {
            var candidate = candidates.get(index);
            var hit = candidate.hit();
            return new Rank(index + 1, hit.id(), hit.documentName(), hit.versionId(), hit.versionNo(), hit.page(),
                    candidate.score(), candidate.sources());
        }).toList();
    }

    private record Candidate(Hit hit, float score, List<String> sources) {
        Candidate withScore(float value) { return new Candidate(hit, value, sources); }
        Reference reference() { return new Reference(hit.id(), hit.libraryId(), hit.documentId(), hit.versionId(),
                hit.documentName(), hit.versionNo(), hit.page(), hit.content(), score, hit.policyCode(), sources); }
    }

    private record Recall(List<Candidate> dense, List<Candidate> keywords, boolean available) {
        List<Candidate> fused() { return fuse(dense, keywords); }
    }

    private final class Run {
        private final Scope scope;
        private final Long library;
        private final boolean debug;
        private final Strategy strategy;
        private final java.util.SequencedSet<String> notices = new LinkedHashSet<>();
        private final Map<String, Long> latency = new LinkedHashMap<>();
        private final List<ModelCall> usage = new ArrayList<>();

        private final AiTelemetry telemetry;
        private int noted;

        Run(Scope scope, Long library, boolean debug, Strategy strategy, AiTelemetry telemetry) {
            this.scope = scope;
            this.library = library;
            this.debug = debug;
            this.strategy = strategy;
            this.telemetry = telemetry;
        }

        /** 只记录代码产生的失败分类，避免存储问题、改写词或文档原文。 */
        void timing(String phase, long start) {
            long nanos = System.nanoTime() - start;
            latency.merge(phase, TimeUnit.NANOSECONDS.toMillis(nanos), Long::sum);
            if (telemetry != null && !phase.equals("total")) {
                boolean degraded = notices.size() > noted;
                telemetry.stage(AiTraceScope.current(), "RAG_PHASE", phase, Instant.now().minusNanos(nanos),
                        degraded ? "DEGRADED" : "OK", degraded ? notices.getLast() : null);
                noted = notices.size();
            }
        }

        List<Candidate> visible(List<Candidate> candidates) { return visible(candidates, scope.current(debug)); }

        List<Candidate> visible(List<Candidate> candidates, IamSession actor) {
            var allowed = Set.copyOf(mapper.activeVersions(scope.tenant(), manager(actor), null, library));
            return candidates.stream().filter(item -> allowed.contains(item.hit().versionId())).toList();
        }
    }

    /** @param rank 当前阶段名次，从 1 开始
     *  @param chunkId MySQL 已核验的切片
     *  @param documentName 授权可见的文档名称
     *  @param versionId 发布版本主键
     *  @param version 文件版本序号
     *  @param page PDF 物理页号
     *  @param score 当前阶段分数，仅同阶段可比
     *  @param sources 实际产生此候选的通道
     */
    public record Rank(int rank, String chunkId, String documentName, long versionId, int version, int page, float score, List<String> sources) {}

    /** @param result 最终证据
     *  @param originalQuery 用户确认的原始查询
     *  @param rewrittenQuery 仅在实际发生重写时返回
     *  @param vectorRanks 通过授权的稠密召回
     *  @param keywordRanks 通过授权的关键词召回
     *  @param fusedRanks RRF 排序
     *  @param rerankRanks 真实重排输出，降级时为空
     *  @param stageMs 各阶段毫秒数
     *  @param modelCalls 已实际发出的供应商请求
     */
    public record Debug(Search result, String originalQuery, String rewrittenQuery, List<Rank> vectorRanks,
                        List<Rank> keywordRanks, List<Rank> fusedRanks, List<Rank> rerankRanks,
                        Map<String, Long> stageMs, List<ModelCall> modelCalls) {}
}
