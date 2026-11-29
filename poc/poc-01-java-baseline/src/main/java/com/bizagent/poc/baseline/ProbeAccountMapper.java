package com.bizagent.poc.baseline;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 查询登录凭证摘要以及请求当下的账号和数据授权。 */
@Mapper
public interface ProbeAccountMapper {

    /** 按已确定的登录名读取账号，不从客户端读取租户权限。 */
    @Select("""
            SELECT username, password_hash, tenant_id, shop_id, enabled
            FROM poc_account
            WHERE username = #{username}
            """)
    ProbeAccount findAccount(@Param("username") String username);
}
