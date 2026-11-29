package com.bizagent.poc.baseline;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** 将隔离库账号接入 Spring Security，保护库内模拟数据范围。 */
@Service
public class ProbeAccountService implements UserDetailsService {

    private final ProbeAccountMapper accounts;

    ProbeAccountService(ProbeAccountMapper accounts) {
        this.accounts = accounts;
    }

    /**
     * 登录时读取密码摘要和启用状态，由 Spring Security 比对密码和建立会话。
     *
     * @param username 用户提交的模拟登录名
     * @return 含当前启用状态的认证主体
     * @throws UsernameNotFoundException 账号不存在
     */
    @Override
    public UserDetails loadUserByUsername(String username) {
        ProbeAccount account = accounts.findAccount(username);
        if (account == null) {
            throw new UsernameNotFoundException("POC account unavailable");
        }
        return User.withUsername(account.username())
                .password(account.passwordHash())
                .authorities("POC_INVENTORY")
                .disabled(!account.enabled())
                .build();
    }

    /**
     * 每次台账读写前依原会话登录名重新查库，验证账号仍启用且请求店铺已授权。
     *
     * @param username 服务端会话中的已认证登录名
     * @param shopId 请求希望访问的店铺
     * @return 从隔离库读取的可信账号范围
     * @throws ResponseStatusException 账号丢失、禁用或店铺不在授权范围时返回 403
     */
    public ProbeAccount requireShop(String username, String shopId) {
        ProbeAccount account = accounts.findAccount(username);
        if (account == null || !account.enabled() || !account.shopId().equals(shopId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "POC scope unavailable");
        }
        return account;
    }
}
