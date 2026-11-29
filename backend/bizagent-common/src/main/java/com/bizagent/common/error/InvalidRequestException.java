package com.bizagent.common.error;

/** 请求参数无法按公开契约解析。异常消息只包含可对外展示的说明。 */
public final class InvalidRequestException extends RuntimeException {

    public InvalidRequestException(String message) {
        super(message);
    }
}
