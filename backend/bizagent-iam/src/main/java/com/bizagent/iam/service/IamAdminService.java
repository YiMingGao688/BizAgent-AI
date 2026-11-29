package com.bizagent.iam.service;

import com.bizagent.common.error.InvalidRequestException;
import com.bizagent.iam.api.IamRequestAccess;
import com.bizagent.iam.api.IamSession;
import com.bizagent.iam.mapper.IamAdminMapper;
import com.bizagent.iam.mapper.IamAdminMapper.AccountRow;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/** 管理已登记主体在当前租户的状态与授权。全局账号及管理角色由既有运维边界维护。 */
@Service
@Profile("local & !demo & !prod & !production")
public class IamAdminService {
    private final IamAdminMapper admin;

    IamAdminService(IamAdminMapper admin) { this.admin = admin; }

    /**
     * 复核当前管理权限后列出本租户的账号、可分配角色和启用店铺，交付前再次确认范围。
     * @param access 按请求复核的 IAM 快照入口
     * @param expectedTenant 浏览器当前页面租户，用于检查范围错配
     * @return 本租户管理数据，无口令字段
     * @throws AccessDeniedException 调用者无管理权或范围已切换
     */
    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public AccountList list(IamRequestAccess access, long expectedTenant) {
        long tenant = requireManager(access, expectedTenant);
        var result = listAccounts(tenant);
        requireManager(access, expectedTenant);
        return result;
    }

    /**
     * 原子替换单个成员在当前租户的状态、业务角色与店铺范围。校验目标和授权版本后保存。
     * @param access 当前请求的可信角色及租户
     * @param expectedTenant 页面范围，仅用于比对
     * @param id 要维护的租户成员
     * @param input 目标状态、预置角色、有效店铺及读到的版本
     * @throws InvalidRequestException 参数重复、不完整或引用未知角色和店铺
     * @throws AccessDeniedException 调用者无权或目标为本租户管理员
     * @throws ResponseStatusException 成员不存在或授权版本已更新
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void replace(IamRequestAccess access, long expectedTenant, long id, Change input) {
        long tenant = requireManager(access, expectedTenant);
        validate(input);
        var account = admin.lockAccount(tenant, id);
        if (account == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "成员不存在。");
        requireManager(access, expectedTenant);
        if (admin.grants(tenant).stream().anyMatch(role -> role.userId() == id && "TENANT_ADMIN".equals(role.code()))) {
            throw new AccessDeniedException("Administrator is protected");
        }
        if (input.revision() != account.revision()) throw changed();
        if (!admin.editableRoles(tenant).stream().map(IamSession.Role::code).collect(Collectors.toSet()).containsAll(input.roleCodes())
                || !admin.editableShops(tenant).stream().map(IamSession.Shop::id).collect(Collectors.toSet()).containsAll(input.shopIds())) {
            throw new InvalidRequestException("角色或店铺超出本租户可授权范围。");
        }
        admin.setMember(tenant, id, input.enabled());
        admin.clearRoles(tenant, id);
        for (String code : input.roleCodes()) if (admin.grantRole(tenant, id, code) != 1) throw changed();
        admin.clearShops(tenant, id);
        for (long shop : input.shopIds()) if (admin.grantShop(tenant, id, shop) != 1) throw changed();
        requireManager(access, expectedTenant);
    }

    /** 只校验已认证选择，外部租户编号不能改变 SQL 使用的实际范围。 */
    private long requireManager(IamRequestAccess access, long expectedTenant) {
        var session = access.current();
        session.requirePermission(IamSession.MANAGE_ACCOUNTS);
        if (session.tenant().id() != expectedTenant) throw new AccessDeniedException("Tenant scope changed");
        return session.tenant().id();
    }

    /** 按租户批量映射角色及店铺，已有管理账号可查看但不能通过此入口变更。 */
    private AccountList listAccounts(long tenant) {
        var roles = admin.grants(tenant).stream().collect(Collectors.groupingBy(IamAdminMapper.AccountRole::userId,
                Collectors.mapping(grant -> new IamSession.Role(grant.code(), grant.name()), Collectors.toList())));
        var shops = admin.shops(tenant).stream().collect(Collectors.groupingBy(IamAdminMapper.AccountShop::userId,
                Collectors.mapping(IamAdminMapper.AccountShop::shopId, Collectors.toList())));
        var rows = admin.accounts(tenant).stream().map(row -> new Account(row, roles.getOrDefault(row.id(), List.of()),
                shops.getOrDefault(row.id(), List.of()))).toList();
        return new AccountList(rows, admin.editableRoles(tenant), admin.editableShops(tenant));
    }

    /** 保留零角色、零店铺的撤权状态，拒绝缺字段和同一授权的重复项。 */
    private void validate(Change input) {
        if (input == null || input.enabled() == null || input.revision() == null || input.revision() < 0
                || input.roleCodes() == null || input.shopIds() == null || input.roleCodes().size() > 3
                || input.shopIds().size() > 100 || input.roleCodes().stream().anyMatch(Objects::isNull)
                || input.shopIds().stream().anyMatch(Objects::isNull)
                || input.roleCodes().stream().distinct().count() != input.roleCodes().size()
                || input.shopIds().stream().distinct().count() != input.shopIds().size()) {
            throw new InvalidRequestException("请提交完整且不重复的成员授权。");
        }
    }

    private ResponseStatusException changed() { return new ResponseStatusException(HttpStatus.CONFLICT, "授权已变化，请重新读取。"); }

    /** @param enabled 当前租户开关
     *  @param roleCodes 允许分配的预置角色编码
     *  @param shopIds 要显式开放的本租户店铺
     *  @param revision 读取时的授权版本
     */
    public record Change(Boolean enabled, List<String> roleCodes, List<Long> shopIds, Integer revision) {}
    /** @param profile 账号基础信息与租户版本
     *  @param roles 当前已分配角色
     *  @param shopIds 当前显式授权店铺
     */
    public record Account(AccountRow profile, List<IamSession.Role> roles, List<Long> shopIds) {}
    /** @param accounts 本租户已登记成员
     *  @param roles 可分配的业务角色
     *  @param shops 本租户可授权店铺
     */
    public record AccountList(List<Account> accounts, List<IamSession.Role> roles, List<IamSession.Shop> shops) {}
}
