package com.bizagent.iam.api;

import java.util.function.Supplier;

/** 让长任务复核发起请求所绑定的服务端会话。 */
@FunctionalInterface
public interface IamRequestAccess {

    String REQUEST_ATTRIBUTE = "bizagent.recheckAccess";

    /**
     * 读取当前账号和授权。会话注销、凭据失效或选店变化时拒绝读取。
     *
     * @return 同一次 HTTP 请求当前有效的 IAM 授权视图
     * @throws org.springframework.security.access.AccessDeniedException 原会话或所选范围已失效
     */
    IamSession current();

    /**
     * 单事件交付期间保持原 HTTP Session 的选择版本。后台身份没有可变的 HTTP 会话。
     * @param delivery 先复核当前授权，再尝试非阻塞写入的短操作
     * @param <T> 交付操作的结果类型
     * @return 交付操作的结果
     * @throws org.springframework.security.access.AccessDeniedException 原绑定会话已失效
     */
    default <T> T withBoundSession(Supplier<T> delivery) {
        return delivery.get();
    }
}
