package com.bizagent.iam.security;

import com.bizagent.iam.mapper.UserAccount;
import org.springframework.security.core.userdetails.User;

import java.util.List;

/** Session 保留主体 ID 和授权版本。Spring Security 在认证成功时清除密码散列。 */
public final class AccountPrincipal extends User {

    private final long userId;
    private final int authVersion;

    AccountPrincipal(UserAccount account) {
        super(account.getUsername(), account.getPasswordHash(), account.isEnabled(), true, true, true, List.of());
        this.userId = account.getId();
        this.authVersion = account.getAuthVersion();
    }

    public long userId() { return userId; }

    public int authVersion() { return authVersion; }
}
