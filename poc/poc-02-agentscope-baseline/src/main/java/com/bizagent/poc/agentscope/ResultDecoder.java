package com.bizagent.poc.agentscope;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.bizagent.poc.agentscope.ProbeProtocol.Evidence;
import com.bizagent.poc.agentscope.ProbeProtocol.Fact;
import com.bizagent.poc.agentscope.ProbeProtocol.Result;
import com.bizagent.poc.agentscope.ProbeProtocol.Status;

/** 使用 Jackson 3 解码模型选择的证据，再由应用生成实际协议结果。 */
final class ResultDecoder {

    private final JsonMapper strict = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    Result decode(String requestId, String selectionJson, Map<String, Fact> observed) {
        if (selectionJson == null || selectionJson.length() > 4096) {
            throw invalid();
        }
        JsonNode selection;
        try {
            selection = strict.readTree(selectionJson);
        } catch (RuntimeException problem) {
            throw invalid();
        }
        if (selection == null || !selection.isObject() || selection.size() != 1
                || !selection.has("evidence")) {
            throw invalid();
        }

        JsonNode references = selection.get("evidence");
        if (!references.isArray() || references.isEmpty() || references.size() > 8) {
            throw invalid();
        }
        var seen = new HashSet<String>();
        var facts = new ArrayList<Fact>();
        for (JsonNode reference : references) {
            if (!reference.isString() || !seen.add(reference.asString())) {
                throw invalid();
            }
            Fact fact = observed.get(reference.asString());
            if (fact == null) {
                throw invalid();
            }
            facts.add(fact);
        }
        List<Evidence> evidence = facts.stream().map(fact -> new Evidence(fact.ref(), fact.tool())).toList();
        return new Result(requestId, Status.SUCCESS, "已核验 " + facts.size() + " 项工具事实",
                evidence, List.copyOf(facts));
    }

    private InvalidSelection invalid() {
        return new InvalidSelection();
    }

    static final class InvalidSelection extends RuntimeException {
        InvalidSelection() {
            super("Invalid evidence selection");
        }
    }
}
