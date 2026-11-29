package com.bizagent.iam.service;

import com.bizagent.iam.mapper.IamUserMapper;
import com.bizagent.iam.mapper.UserAccount;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.List;

/** 密码由本机配置注入，演示用户仅在首次创建时写入。 */
@Component
@Profile("local & !demo & !prod & !production")
@ConditionalOnProperty(name = "bizagent.iam.seed-password")
class LocalIamFixtures implements ApplicationRunner {

    private static final List<Fixture> ACCOUNTS = List.of(
            new Fixture("atlas.ops", "星河运营", List.of(11L), List.of(11L)),
            new Fixture("boreal.ops", "远山运营", List.of(21L), List.of(21L)),
            new Fixture("atlas.supervisor", "星河主管", List.of(12L), List.of(11L, 12L)),
            new Fixture("atlas.admin", "星河管理员", List.of(13L), List.of(11L, 12L)),
            new Fixture("boreal.admin", "远山管理员", List.of(23L), List.of(21L, 22L)),
            new Fixture("atlas.support", "星河客服", List.of(14L), List.of(12L)),
            new Fixture("shared.ops", "共享运营", List.of(11L, 21L), List.of(11L, 12L, 21L, 22L))
    );

    private final IamUserMapper users;
    private final JdbcTemplate jdbc;
    private final PasswordEncoder encoder;
    private final String seedPassword;
    private final boolean compose;

    LocalIamFixtures(IamUserMapper users, JdbcTemplate jdbc, PasswordEncoder encoder,
                     @Value("${bizagent.iam.seed-password}") String seedPassword, Environment environment) {
        this.users = users;
        this.jdbc = jdbc;
        this.encoder = encoder;
        this.seedPassword = seedPassword;
        this.compose = environment.acceptsProfiles(Profiles.of("compose"));
    }

    /**
     * Flyway 完成后为新账号写入 BCrypt 散列和授权关系。现有账号、禁用状态和撤权保持原样。
     *
     * @param args 应用启动参数，账号数据来自本机环境配置
     * @throws IllegalArgumentException 配置的测试口令超出 BCrypt 可用长度
     */
    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (compose && (!seedPassword.matches("[0-9a-fA-F]{48}") || seedPassword.chars().distinct().count() < 6)) {
            throw new IllegalArgumentException("Compose requires a separately generated fixture password");
        }
        if (seedPassword.isBlank()) {
            return;
        }
        int length = seedPassword.getBytes(StandardCharsets.UTF_8).length;
        if (length < 12 || length > 72) {
            throw new IllegalArgumentException("Local fixture password must be 12–72 UTF-8 bytes");
        }
        ACCOUNTS.forEach(this::createIfMissing);
    }

    /** 在同一事务内创建账号和租户角色、店铺授权。 */
    private void createIfMissing(Fixture fixture) {
        if (users.findForLogin(fixture.username()) != null) {
            return;
        }
        var account = UserAccount.fixture(fixture.username(), fixture.displayName(), encoder.encode(seedPassword));
        users.insert(account);
        long userId = account.getId();
        for (var role : fixture.roles()) {
            jdbc.update("""
                    INSERT INTO sys_user_role (user_id, tenant_id, role_id)
                    SELECT ?, tenant_id, id FROM sys_role WHERE id = ?
                    """, userId, role);
        }
        for (var shop : fixture.shops()) {
            jdbc.update("""
                    INSERT INTO sys_user_shop (user_id, tenant_id, shop_id)
                    SELECT ?, tenant_id, id FROM biz_shop WHERE id = ?
                    """, userId, shop);
        }
    }

    private record Fixture(String username, String displayName, List<Long> roles, List<Long> shops) {}
}
