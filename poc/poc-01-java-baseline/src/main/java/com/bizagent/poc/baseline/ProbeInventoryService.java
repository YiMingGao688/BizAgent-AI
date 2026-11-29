package com.bizagent.poc.baseline;

import java.util.List;
import java.util.regex.Pattern;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** 在 POC 的隔离库内验证授权查询、模拟写入与事务。 */
@Service
public class ProbeInventoryService {

    private static final Pattern SKU = Pattern.compile("[A-Z][A-Z0-9_-]{0,31}");

    private final ProbeAccountService accounts;
    private final ProbeItemMapper items;

    ProbeInventoryService(ProbeAccountService accounts, ProbeItemMapper items) {
        this.accounts = accounts;
        this.items = items;
    }

    /**
     * 先重查账号和店铺授权，再按可信租户与店铺读取明细及 XML 聚合。
     *
     * @param username 服务端会话登录名
     * @param shopId 请求中的店铺，由服务端检查归属
     * @return 同一授权范围的模拟台账快照
     * @throws ResponseStatusException 账号失效或店铺越权
     */
    @Transactional(readOnly = true)
    public ShopSnapshot list(String username, String shopId) {
        ProbeAccount account = accounts.requireShop(username, shopId);
        List<ItemView> scopedItems = items.selectList(Wrappers.<ProbeItem>lambdaQuery()
                        .eq(ProbeItem::getTenantId, account.tenantId())
                        .eq(ProbeItem::getShopId, account.shopId())
                        .orderByAsc(ProbeItem::getSku))
                .stream()
                .map(item -> new ItemView(item.getSku(), item.getUnits()))
                .toList();
        int totalUnits = items.sumVisibleUnits(account.username(), account.tenantId(), account.shopId());
        return new ShopSnapshot(account.shopId(), totalUnits, scopedItems);
    }

    /**
     * 验证当前授权和输入后，在可信租户与店铺内插入模拟台账行。
     * 方法参与 Spring 管理的本地事务，对外只返回允许展示的字段。
     *
     * @param username 服务端会话登录名
     * @param shopId 请求中的店铺，由服务端检查归属
     * @param sku 模拟商品编号
     * @param units 检查为非负且不超过样例上限的模拟数量
     * @return 新台账行的模拟结果
     * @throws ResponseStatusException 授权失效或输入无效
     */
    @Transactional
    public ItemView create(String username, String shopId, String sku, Integer units) {
        ProbeAccount account = accounts.requireShop(username, shopId);
        if (sku == null || !SKU.matcher(sku).matches() || units == null || units < 0 || units > 10_000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid POC item");
        }
        items.insert(new ProbeItem(account.tenantId(), account.shopId(), sku, units));
        return new ItemView(sku, units);
    }

    /**
     * 只读接口的台账汇总。
     *
     * @param shopId 服务端确认的授权店铺
     * @param totalUnits 同一授权范围内经 XML 查询汇总的数量
     * @param items 当前店铺中允许查看的行
     */
    public record ShopSnapshot(String shopId, int totalUnits, List<ItemView> items) {
    }

    /**
     * 用于 JSON 往返检查的模拟台账结果。
     *
     * @param sku 模拟商品编号
     * @param units 模拟数量
     */
    public record ItemView(String sku, int units) {
    }
}
