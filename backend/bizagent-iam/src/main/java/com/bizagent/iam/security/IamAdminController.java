package com.bizagent.iam.security;

import com.bizagent.iam.api.IamRequestAccess;
import com.bizagent.iam.service.IamAdminService;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** 租户管理员入口。当前认证范围由 Session 复核过滤器提供。 */
@RestController
@Profile("local & !demo & !prod & !production")
@RequestMapping("/api/iam/accounts")
class IamAdminController {
    private final IamAdminService service;

    IamAdminController(IamAdminService service) { this.service = service; }

    /** 仅返回具有当前租户管理权限的受理者可见的成员。 */
    @GetMapping
    ResponseEntity<IamAdminService.AccountList> list(@RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess access,
                                                   @RequestParam long tenantId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.list(access, tenantId));
    }

    /** 通过既有 CSRF 保护，原子替换单个成员的本租户授权。 */
    @PutMapping("/{id}")
    ResponseEntity<Void> replace(@RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess access,
                                 @RequestParam long tenantId, @PathVariable long id, @RequestBody IamAdminService.Change input) {
        service.replace(access, tenantId, id, input);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }
}
