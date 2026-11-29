package com.bizagent.iam.mapper;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/** IAM 内部账号映射，仅用于读取认证和会话复核资料。 */
@TableName("sys_user")
public class UserAccount {

    /** 全局登录主体主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 唯一的规范化登录名。 */
    private String username;

    /** 工具栏显示名。 */
    private String displayName;

    /** BCrypt 散列，登录查询才读取。 */
    private String passwordHash;

    /** 账号启用状态。 */
    private boolean enabled;

    /** 账号失效版本。 */
    private int authVersion;

    /** 构造本机模拟账号，由数据库生成数值主键。 */
    public static UserAccount fixture(String username, String displayName, String passwordHash) {
        var account = new UserAccount();
        account.username = username;
        account.displayName = displayName;
        account.passwordHash = passwordHash;
        account.enabled = true;
        return account;
    }

    public Long getId() { return id; }

    public String getUsername() { return username; }

    public String getDisplayName() { return displayName; }

    public String getPasswordHash() { return passwordHash; }

    public boolean isEnabled() { return enabled; }

    public int getAuthVersion() { return authVersion; }
}
