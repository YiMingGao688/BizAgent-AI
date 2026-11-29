package com.bizagent.poc.baseline;

/**
 * 隔离测试库中的账号凭证摘要及数据范围。
 *
 * @param username 模拟登录名，取自账号记录
 * @param passwordHash 模拟账号密码散列，仅供认证
 * @param tenantId 账号所属租户
 * @param shopId 账号获准访问的店铺
 * @param enabled 账号当前是否启用
 */
public record ProbeAccount(String username, String passwordHash, String tenantId, String shopId, boolean enabled) {
}
