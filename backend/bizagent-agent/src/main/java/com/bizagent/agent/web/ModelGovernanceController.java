package com.bizagent.agent.web;

import com.bizagent.agent.governance.GovernanceService;
import com.bizagent.agent.governance.ModelRouter;
import com.bizagent.iam.api.IamRequestAccess;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

/** 租户治理接口。管理员会话必须复核选店，浏览器防缓存及 Session CSRF 由现有链路处理。 */
@RestController
@RequestMapping("/api/governance")
@Profile("local & !demo & !prod & !production")
class ModelGovernanceController {
    private final GovernanceService governance;

    ModelGovernanceController(GovernanceService governance) { this.governance = governance; }

    /** 显示当前配置和已有调用。查询不会产生任何模型请求。 */
    @GetMapping("/overview")
    ResponseEntity<GovernanceService.Overview> overview(@RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess access,
                                                       @RequestParam long tenantId, @RequestParam long shopId,
                                                       @RequestParam(defaultValue = "false") boolean simulated) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(governance.overview(access, tenantId, shopId, simulated));
    }

    /** 只按已授权租户及店铺查询一个 Trace。 */
    @GetMapping("/traces/{id}")
    ResponseEntity<GovernanceService.Trace> trace(@RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess access,
                                                  @RequestParam long tenantId, @RequestParam long shopId, @PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(governance.trace(access, tenantId, shopId, id));
    }

    /** 动态选择已部署的模型，密钥和供应商客户端配置仍由部署管理。 */
    @PutMapping("/policy")
    ModelRouter.Policy policy(@RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess access,
                              @RequestBody PolicyChange input) {
        return governance.change(access, input.tenantId(), input.shopId(), input.mode(), input.modelKey());
    }

    /** @param tenantId 页面期望租户
     *  @param shopId 页面期望店铺
     *  @param mode 所选路由模式
     *  @param modelKey 服务端配置的模型目录键
     */
    record PolicyChange(long tenantId, long shopId, ModelRouter.Mode mode, String modelKey) {}
}
