package com.bizagent.iam.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.apache.ibatis.annotations.Mapper;

/** 用户表查询集中在 IAM 内，使用 MyBatis-Plus 的参数化条件。 */
@Mapper
public interface IamUserMapper extends BaseMapper<UserAccount> {

    /** 按规范化用户名读取登录所需的密码散列及账号状态。 */
    default UserAccount findForLogin(String username) {
        return selectOne(Wrappers.<UserAccount>lambdaQuery().eq(UserAccount::getUsername, username));
    }

    /** 复核会话时仅读取身份、状态和版本，避免再次加载密码散列。 */
    default UserAccount findForSession(long userId) {
        return selectOne(Wrappers.<UserAccount>lambdaQuery()
                .select(UserAccount::getId, UserAccount::getUsername, UserAccount::getDisplayName,
                        UserAccount::isEnabled, UserAccount::getAuthVersion)
                .eq(UserAccount::getId, userId));
    }
}
