package com.bizagent.knowledge.service;

/** 知识依赖的稳定错误码，用于 UI 状态和重试，避免泄露第三方错误内容。 */
final class KnowledgeUnavailable extends RuntimeException {
    KnowledgeUnavailable(String code) {
        super(code);
    }
}
