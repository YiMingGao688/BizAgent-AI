package com.bizagent.business.web;

import com.bizagent.business.api.query.DashboardSnapshot;
import com.bizagent.business.service.DashboardDemoService;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 提供本地 demo 工作台的只读 HTTP 入口。 */
@RestController
@Profile("demo & !local & !prod & !production")
public class DashboardDemoController {

    private final DashboardDemoService dashboard;

    DashboardDemoController(DashboardDemoService dashboard) {
        this.dashboard = dashboard;
    }

    /** 查询固定模拟店铺的指定周期，默认返回最近七个完整自然日。 */
    @GetMapping("/api/dashboard")
    public DashboardSnapshot getDashboard(@RequestParam(defaultValue = "7d") String period) {
        return dashboard.getSnapshot(period);
    }
}
