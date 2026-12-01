package com.bizagent.iam.api;

import java.util.Collection;

/** 供跨模块后台任务和业务事务复核授权的 IAM 公开接口。 */
public interface IamAuthority {

    /**
     * 从当前账号、角色和店铺授权重新建立可信视图。
     * @param userId 应用持久化的账号主键
     * @param authVersion 受理时记录的账号授权版本
     * @param selection 服务端绑定的租户及店铺
     * @return 当前仍有效的 IAM 视图
     * @throws org.springframework.security.authentication.CredentialsExpiredException 账号或版本已失效
     */
    IamSession current(long userId, int authVersion, IamSession.Selection selection);

    /**
     * 在调用方事务中锁住人物、店铺与动作授权，再取得当前身份。
     * @param userId 业务记录中的行动者
     * @param tenantId 可信租户
     * @param shopId 可信店铺
     * @param permission 业务动作要求的权限
     * @return 可在当前事务中执行该动作的 IAM 视图
     * @throws org.springframework.security.access.AccessDeniedException 当前动作未获授权
     */
    IamSession lockActionGrant(long userId, long tenantId, long shopId, String permission);

    /**
     * 在调用方事务中持有本次交付依赖的实际权限行，直到单个事件写入出口结束。
     * @param identity 已绑定且由服务端确定用户与店铺的身份
     * @param permissions 该事件依赖的业务和引用读取权限
     * @throws org.springframework.security.access.AccessDeniedException 任一权限在加锁时已失效
     */
    void lockShopPermissions(IamSession identity, Collection<String> permissions);

    /**
     * 核验动作权限并取得可持久化的账号版本，供后台重新复核。
     * @param userId 已认证的账号
     * @param tenantId 可信租户
     * @param shopId 可信店铺
     * @param permission 受理动作要求的权限
     * @return 当前账号授权版本
     * @throws org.springframework.security.access.AccessDeniedException 当前动作未获授权
     * @throws org.springframework.security.authentication.CredentialsExpiredException 当前账号已失效
     */
    int actionVersion(long userId, long tenantId, long shopId, String permission);
}
