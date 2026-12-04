package com.bizagent.knowledge.service;

import java.text.Normalizer;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** 稠密召回的第二道相关性判断。算法只核对授权候选，不扩大搜索范围或重排。 */
final class DenseRelevance {
    private static final Pattern IDENTIFIER = Pattern.compile("[a-z0-9]+(?:[-_.][a-z0-9]+)*");
    private static final Pattern LETTER = Pattern.compile("[a-z]");
    private static final Pattern NUMBER_OR_SEPARATOR = Pattern.compile("[0-9_-]");
    private static final Pattern WORD = Pattern.compile("[\\p{IsHan}a-z]", Pattern.CASE_INSENSITIVE);
    private static final Set<String> GENERIC_TERMS = Set.of("bizagent", "pdf", "sku", "公司", "模拟", "企业", "制度", "资料",
            "示例", "请问", "哪个", "哪些", "怎么", "如何", "什么", "时候", "哪里", "查询", "关于", "按照", "根据",
            "这个", "那个", "告诉", "一下");

    private DenseRelevance() {}

    /** 提取需要由制度原文逐字匹配的编号。SKU 是经营对象，可查询适用于多个 SKU 的通用制度。 */
    static Set<String> identifiers(String text) {
        return IDENTIFIER.matcher(normalize(text)).results().map(result -> result.group())
                .filter(code -> code.length() >= 4 && LETTER.matcher(code).find()
                        && NUMBER_OR_SEPARATOR.matcher(code).find() && !code.startsWith("sku-"))
                .collect(Collectors.toUnmodifiableSet());
    }

    /** BM25 命中还要有分词后的实词交集。常见套话、单字和数字不能作唯一佐证。 */
    static Set<String> meaningfulTerms(List<String> tokens) {
        return tokens.stream().map(DenseRelevance::normalize).filter(term -> term.codePointCount(0, term.length()) >= 2
                && WORD.matcher(term).find() && !GENERIC_TERMS.contains(term)).collect(Collectors.toUnmodifiableSet());
    }

    /** 每个请求编号都须在最终可交付的切片集合中得到完整词匹配，避免用部分命中回答多个编号。 */
    static boolean allIdentifiersSupported(Set<String> requested, List<String> excerpts) {
        var uncovered = new HashSet<>(requested);
        for (String excerpt : excerpts) uncovered.removeAll(identifiers(excerpt));
        return uncovered.isEmpty();
    }

    private static String normalize(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).strip();
    }
}
