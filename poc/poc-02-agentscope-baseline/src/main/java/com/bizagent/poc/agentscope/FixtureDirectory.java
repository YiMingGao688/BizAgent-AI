package com.bizagent.poc.agentscope;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** 服务端合成身份和授权，只用于验证当前请求范围。 */
final class FixtureDirectory {

    static final String INVENTORY = "queryInventory";
    static final String SALES = "querySalesStatistics";
    static final Set<String> ALL_TOOLS = Set.of(INVENTORY, SALES);

    static final Actor ALICE = new Actor("operator-a", "tenant-a", "shop-01");
    static final Actor BOB = new Actor("operator-b", "tenant-b", "shop-01");
    static final Actor INVENTORY_ONLY = new Actor("observer-a", "tenant-a", "shop-01");
    static final Actor NO_TOOLS = new Actor("restricted-a", "tenant-a", "shop-01");

    private final Map<Actor, Set<String>> grants = new ConcurrentHashMap<>(Map.of(
            ALICE, ALL_TOOLS, BOB, ALL_TOOLS, INVENTORY_ONLY, Set.of(INVENTORY), NO_TOOLS, Set.of()));

    List<Actor> actors() {
        return List.of(ALICE, BOB, INVENTORY_ONLY, NO_TOOLS);
    }

    Set<String> tools(Actor actor) {
        return grants.getOrDefault(actor, Set.of());
    }

    void revoke(Actor actor) {
        grants.remove(actor);
    }

    /**
     * 运行上下文的可信主体，由应用选择。
     *
     * @param userId 服务器识别的模拟登录名
     * @param tenantId 模拟账号的租户
     * @param shopId 模拟账号的授权店铺
     */
    record Actor(String userId, String tenantId, String shopId) {
        String scopedUserId() {
            return tenantId + "/" + userId;
        }
    }
}
