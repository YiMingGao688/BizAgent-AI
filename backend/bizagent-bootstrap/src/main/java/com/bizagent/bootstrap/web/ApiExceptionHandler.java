package com.bizagent.bootstrap.web;

import com.bizagent.common.error.ApiError;
import com.bizagent.common.error.InvalidRequestException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/** 将公开输入错误及 MVC 错误映射为统一响应，并保留 HTTP 状态和协议响应头。 */
@RestControllerAdvice
class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    @ExceptionHandler(InvalidRequestException.class)
    ResponseEntity<ApiError> invalidRequest(InvalidRequestException error) {
        return ResponseEntity.badRequest().body(new ApiError("INVALID_REQUEST", error.getMessage()));
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception error, Object body, HttpHeaders headers,
                                                             HttpStatusCode status, WebRequest request) {
        var problem = status.is5xxServerError()
                ? new ApiError("INTERNAL_ERROR", "服务暂时无法处理请求。")
                : new ApiError("HTTP_" + status.value(), "请求无法处理，请检查参数或请求方式。");
        return super.handleExceptionInternal(error, problem, headers, status, request);
    }
}
