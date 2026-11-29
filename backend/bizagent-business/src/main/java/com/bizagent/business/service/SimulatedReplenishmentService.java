package com.bizagent.business.service;

import com.bizagent.business.api.command.ReplenishmentOperations;
import com.bizagent.business.api.query.BusinessQueries;
import com.bizagent.business.api.query.ReplenishmentAdvice;
import com.bizagent.business.mapper.ReplenishmentMapper;
import com.bizagent.iam.api.IamSession;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

/** 单 SKU 的补货复核和模拟建单。审批、执行领取与用例审计由执行模块负责。 */
@Service
@Profile("local & !demo & !prod & !production")
public class SimulatedReplenishmentService implements ReplenishmentOperations {
    private final BusinessQueries queries;
    private final ReplenishmentMapper mapper;

    SimulatedReplenishmentService(BusinessQueries queries, ReplenishmentMapper mapper) {
        this.queries = queries;
        this.mapper = mapper;
    }

    /**
     * 锁定当前政策与同店 SKU，复核无待到货单，再按当前业务事实计算提案。
     *
     * @param actor 已通过动作授权的当前店铺经营身份
     * @param sku 待核验的 SKU
     * @param version 上游已核验或冻结的政策版本
     * @return 经复算的建议量、资格和事实快照
     * @throws ResponseStatusException 政策、在途、库存或销量已不满足补货条件
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = ResponseStatusException.class)
    public Proposal assess(IamSession actor, String sku, String version) {
        var shop = actor.requireShop(BusinessQueries.INVENTORY_READ, null, null);
        String active = mapper.lockPolicy(shop.tenantId());
        if (active == null || !active.equals(version)) throw invalid("补货政策已失效。");
        Long skuId = mapper.lockSku(shop.tenantId(), shop.id(), sku);
        if (skuId == null) throw invalid("SKU 或库存快照已失效。");
        if (mapper.pending(shop.tenantId(), shop.id(), skuId)) throw invalid("同一店铺 SKU 已有待到货单。");
        var stock = queries.skuInventory(actor, sku);
        var contributions = queries.salesContribution(actor, BusinessQueries.SIMULATED_ANALYSIS_DATE, 7);
        var units = contributions.rows().stream().filter(row -> sku.equals(row.sku())).findFirst().orElse(null);
        var decision = ReplenishmentAdvice.evaluate(shop.tenantId(), shop.id(), stock, contributions.summary(), units, true);
        if (decision.quantity() == null) throw invalid(decision.message());
        return Proposal.of(stock, contributions.summary(), units, active, decision.quantity());
    }

    /**
     * 在执行模块的业务事务中，按原批准版本先查回执，再复核冻结提案并创建待到货单。
     * 调用方须已锁定草案及批准领取，在同一事务写入执行成功和业务审计。
     *
     * @param actor 经当次审批与执行授权校验的当前店铺身份
     * @param draft 草案稳定标识
     * @param approvedVersion 唯一批准版本
     * @param frozen 已冻结且已批准的权威提案
     * @return 原回执或当次写入的模拟待到货单
     * @throws ResponseStatusException 业务参数变化或资格失效
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = ResponseStatusException.class)
    public Receipt create(IamSession actor, String draft, int approvedVersion, Proposal frozen) {
        var shop = actor.requireShop(BusinessQueries.INVENTORY_READ, null, null);
        var original = receipt(shop.tenantId(), shop.id(), draft, approvedVersion);
        if (original != null) return original;
        var fresh = assess(actor, frozen.sku(), frozen.policyVersion());
        if (!frozen.matches(fresh)) throw invalid("库存、销量或建议量已变化，请重新分析。");
        mapper.insert("SIM-" + UUID.randomUUID(), shop.tenantId(), shop.id(), fresh.skuId(), draft, approvedVersion,
                fresh.quantity());
        return receipt(shop.tenantId(), shop.id(), draft, approvedVersion);
    }

    /**
     * 按调用方已授权的店铺和原批准版本定位权威业务结果。
     *
     * @param tenant 当前可信租户
     * @param shop 当前可信店铺
     * @param draft 原草案标识
     * @param approvedVersion 原批准版本
     * @return 唯一的模拟单回执，尚未提交时为空
     */
    @Override
    public Receipt receipt(long tenant, long shop, String draft, int approvedVersion) {
        return mapper.receipt(tenant, shop, draft, approvedVersion);
    }

    /** 合法条件变化是业务冲突，可在执行模块记录失效原因。 */
    private ResponseStatusException invalid(String reason) {
        return new ResponseStatusException(HttpStatus.CONFLICT, reason);
    }
}
