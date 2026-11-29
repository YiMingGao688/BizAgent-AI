package com.bizagent.business.service;

import com.bizagent.common.error.InvalidRequestException;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Set;

/** 将台账筛选参数归一化后绑定到 SQL。 */
final class BusinessReadParameters {
    private BusinessReadParameters() {}

    /** 分页上限避免一次请求读取过多明细，偏移用 long 防止乘法溢出。 */
    static long offset(int page, int size) {
        if (page < 1 || size < 1 || size > 100) {
            throw new InvalidRequestException("页码必须大于零，每页支持 1 至 100 条。");
        }
        return ((long) page - 1) * size;
    }

    /** LIKE 的占位符按普通字符搜索，用户输入不会改变搜索表达式。 */
    static String pattern(String keyword, boolean prefix) {
        if (keyword == null || keyword.isBlank()) {
            return null;
        }
        String value = keyword.strip();
        if (value.length() > 80) {
            throw new InvalidRequestException("搜索词最多 80 个字符。");
        }
        value = value.replace("!", "!!").replace("%", "!%").replace("_", "!_");
        return (prefix ? "" : "%") + value + "%";
    }

    /** 过滤只接受台账定义的状态码。 */
    static String status(String value, Set<String> supported) {
        if (value == null || value.isBlank()) {
            return null;
        }
        if (!supported.contains(value)) {
            throw new InvalidRequestException("筛选状态不受支持。");
        }
        return value;
    }

    /** 对不存在或不属于当前范围的主键返回相同的结果，避免暴露其他店铺资源。 */
    static <T> T found(T value) {
        if (value == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return value;
    }
}
