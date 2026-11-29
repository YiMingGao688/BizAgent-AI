package com.bizagent.poc.agentscope;

import io.agentscope.extensions.model.dashscope.DashScopeChatModel;

/** 候选 DashScope 适配器，仅由获准的真实模型探针显式使用。 */
final class QwenCandidate {

    private QwenCandidate() {
    }

    static DashScopeChatModel build(String apiKey, String modelId) {
        if (apiKey == null || apiKey.isBlank() || modelId == null || modelId.isBlank()) {
            throw new IllegalArgumentException("Qwen configuration is incomplete");
        }
        return DashScopeChatModel.builder()
                .apiKey(apiKey)
                .modelName(modelId)
                .enableSearch(false)
                .enableEncrypt(false)
                .stream(true)
                .build();
    }
}
