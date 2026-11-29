package com.bizagent.common.error;

/**
 * HTTP 入口统一返回的公开错误。
 *
 * @param code 稳定错误标识
 * @param message 可直接展示给用户的错误说明
 */
public record ApiError(String code, String message) {
}
