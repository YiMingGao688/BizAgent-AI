package com.bizagent.business.web;

import com.bizagent.business.api.query.DashboardSnapshot;
import com.bizagent.business.service.BusinessReportService;
import com.bizagent.iam.api.IamSession;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** local 工作台查询当前已授权店铺的模拟数据库事实。 */
@RestController
@Profile("local & !demo & !prod & !production")
class DashboardLocalController {

    private final BusinessReportService dashboard;

    DashboardLocalController(BusinessReportService dashboard) {
        this.dashboard = dashboard;
    }

    /** 将预期范围交给业务服务比对，并按当前店铺读取两期数据库统计。 */
    @GetMapping("/api/dashboard")
    DashboardSnapshot getDashboard(@RequestAttribute(IamSession.REQUEST_ATTRIBUTE) IamSession access,
                                   @RequestParam(defaultValue = "7d") String period,
                                   @RequestParam(required = false) Long tenantId,
                                   @RequestParam(required = false) Long shopId) {
        return dashboard.dashboard(access, period, tenantId, shopId);
    }
}
