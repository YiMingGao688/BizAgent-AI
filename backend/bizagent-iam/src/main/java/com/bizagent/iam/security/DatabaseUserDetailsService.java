package com.bizagent.iam.security;

import com.bizagent.iam.mapper.IamUserMapper;
import com.bizagent.iam.mapper.IamScopeMapper;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

import java.util.Locale;
import java.util.regex.Pattern;

/** 通过全局登录名定位 Spring Security 认证主体。 */
@Service
@Profile("local & !demo & !prod & !production")
class DatabaseUserDetailsService implements UserDetailsService {

    private static final Pattern VALID_LOGIN = Pattern.compile("[a-z0-9][a-z0-9._-]{2,63}");

    private final IamUserMapper users;
    private final IamScopeMapper scopes;

    DatabaseUserDetailsService(IamUserMapper users, IamScopeMapper scopes) {
        this.users = users;
        this.scopes = scopes;
    }

    /**
     * 规范化登录名后读取账号，至少需要一个有效租户。框架检查启用状态并用 BCrypt 匹配提交的密码。
     *
     * @param username 表单输入的登录名
     * @return 当前账号及其认证所需数据
     * @throws UsernameNotFoundException 用户名格式不符或账号不存在
     */
    @Override
    public UserDetails loadUserByUsername(String username) {
        String login = username.strip().toLowerCase(Locale.ROOT);
        if (!VALID_LOGIN.matcher(login).matches()) {
            throw new UsernameNotFoundException("Account unavailable");
        }
        var account = users.findForLogin(login);
        if (account == null || scopes.findTenants(account.getId()).isEmpty()) {
            throw new UsernameNotFoundException("Account unavailable");
        }
        return new AccountPrincipal(account);
    }
}
