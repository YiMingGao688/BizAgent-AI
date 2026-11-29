package com.bizagent.poc.baseline;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** BaseMapper 验证持久化，XML 验证授权范围关联和聚合。 */
@Mapper
public interface ProbeItemMapper extends BaseMapper<ProbeItem> {

    /** 在当前账号、租户、店铺范围内汇总模拟数量，空结果为零。 */
    int sumVisibleUnits(@Param("username") String username,
                        @Param("tenantId") String tenantId,
                        @Param("shopId") String shopId);
}
