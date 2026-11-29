package com.bizagent.iam.api;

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
}
