package com.bizagent.agent.service;

import com.bizagent.agent.dto.ConversationViews.HistoryTurn;
import com.bizagent.agent.dto.ConversationViews.TaskStatus;
import com.bizagent.agent.dto.ConversationViews.TurnContext;
import com.bizagent.agent.mapper.ConversationMapper;
import com.bizagent.agent.mapper.ConversationMapper.Owner;
import com.bizagent.agent.mapper.ConversationMapper.TaskRow;
import com.bizagent.business.api.query.BusinessQueries;
import com.bizagent.iam.api.IamAuthority;
import com.bizagent.iam.api.IamSession;
import com.bizagent.knowledge.api.KnowledgeQueries;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

import static com.bizagent.agent.dto.AgentAnswer.Focus.INVENTORY;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 只读测试同会话上下文的序列、范围和撤权处理。 */
class AgentConversationStoreTest {
    private final ConversationMapper mapper = mock(ConversationMapper.class);
    private final KnowledgeQueries knowledge = mock(KnowledgeQueries.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private final AgentConversationStore store = new AgentConversationStore(mapper, json, knowledge, mock(IamAuthority.class),
            mock(PlatformTransactionManager.class));
    private final IamSession access = access();
    private final AgentConversationStore.Scope scope = AgentConversationStore.bind(() -> access, 1, 11);

    @Test
    void retainsEightMostRecentRoundsInChronologicalOrder() {
        var owner = new Owner(7, 1, 11);
        var rows = IntStream.rangeClosed(1, 9)
                .mapToObj(number -> answer(Integer.toString(number), "第 " + number + " 轮问题", "已核验销量。",
                        "ANSWER", "UNITS", false, List.of())).toList().reversed();
        when(mapper.recentAnswers(eq(owner), eq("conversation"), anyInt()))
                .thenAnswer(call -> rows.stream().limit(call.getArgument(2, Integer.class)).toList());

        var turns = store.memory(scope, "conversation").history().turns();

        assertEquals(IntStream.rangeClosed(2, 9).mapToObj(number -> "第 " + number + " 轮问题").toList(),
                turns.stream().map(HistoryTurn::question).toList());
        verify(mapper).recentAnswers(owner, "conversation", 8);
    }

    @Test
    void includesRecentQuestionsAndOnlyTheVerifiedAnswerSummaryInChronologicalOrder() {
        var newest = answer("3", "SKU-A 的库存呢？", "SKU-A 可售 20 件。", "ANSWER", "INVENTORY", true,
                List.of(Map.of("tool", "queryInventory", "arguments", Map.of("sku", "SKU-A"), "data", "原始工具载荷")));
        var middle = answer("2", "我想看一下库存", "请指定一个 SKU。", "CLARIFY", "CLARIFY", false, List.of());
        String longSummary = "🧾".repeat(401);
        var oldest = answer("1", "补货政策是什么？", longSummary, "ANSWER", "KNOWLEDGE", false, List.of(citation("1-2")));
        when(mapper.recentAnswers(new Owner(7, 1, 11), "conversation", 8)).thenReturn(List.of(newest, middle, oldest));

        var context = store.memory(scope, "conversation");

        assertEquals("SKU-A", context.sku());
        assertEquals(INVENTORY, context.focus());
        assertEquals(List.of(new HistoryTurn("补货政策是什么？", "🧾".repeat(400)),
                new HistoryTurn("我想看一下库存", "请指定一个 SKU。"),
                new HistoryTurn("SKU-A 的库存呢？", "SKU-A 可售 20 件。")), context.history().turns());
        assertEquals(Set.of(BusinessQueries.INVENTORY_READ, KnowledgeQueries.READ), context.history().permissions());
        assertEquals(List.of("1-2"), context.history().citations());
        verify(knowledge).requireReferences(access, List.of("1-2"));
    }

    @Test
    void stopsAtRevokedCitationWithoutSubstitutingAnOlderTopic() {
        var revoked = answer("2", "查询旧制度", "旧制度内容", "ANSWER", "KNOWLEDGE", false, List.of(citation("1-2")));
        var older = answer("1", "查另一个商品", "旧商品的库存为 20 件", "ANSWER", "INVENTORY", false, List.of());
        when(mapper.recentAnswers(new Owner(7, 1, 11), "conversation", 8)).thenReturn(List.of(revoked, older));
        doThrow(new AccessDeniedException("引用已撤权")).when(knowledge).requireReferences(access, List.of("1-2"));

        assertEquals(TurnContext.EMPTY, store.memory(scope, "conversation"));
    }

    @Test
    void retainsVisibleNewerContextButNeverReadsPastARevokedRound() {
        var newest = answer("3", "看最近七天销量", "两期销量 840、1000 件。", "ANSWER", "UNITS", false,
                List.of(Map.of("tool", "querySalesStatistics", "arguments", Map.of("days", 7))));
        var revoked = answer("2", "查询旧制度", "旧制度内容", "ANSWER", "KNOWLEDGE", false, List.of(citation("1-2")));
        var oldest = answer("1", "查另一条制度", "更早的内容", "ANSWER", "KNOWLEDGE", false, List.of(citation("3-4")));
        when(mapper.recentAnswers(new Owner(7, 1, 11), "conversation", 8)).thenReturn(List.of(newest, revoked, oldest));
        doThrow(new AccessDeniedException("引用已撤权")).when(knowledge).requireReferences(access, List.of("1-2"));

        var context = store.memory(scope, "conversation");

        assertEquals(7, context.days());
        assertEquals(List.of(new HistoryTurn("看最近七天销量", "两期销量 840、1000 件。")), context.history().turns());
        assertTrue(context.history().citations().isEmpty());
        verify(knowledge, never()).requireReferences(access, List.of("3-4"));
    }

    /** 构造与 MySQL 已完成任务一致的公开问答快照。 */
    private TaskRow answer(String id, String question, String summary, String status, String focus, boolean inventory,
                           List<Map<String, Object>> evidence) {
        var result = json.writeValueAsString(Map.of("status", status, "summary", summary, "focus", focus, "evidence", evidence));
        return new TaskRow(id, "conversation", TaskStatus.SUCCEEDED, "CONTROLLED", "fixture", inventory, "[]", null, null,
                question, result, null);
    }

    /** 用独立的工具载荷验证只有摘要文本进入历史。 */
    private Map<String, Object> citation(String id) {
        return Map.of("tool", "searchKnowledge", "arguments", Map.of("query", "模拟制度"),
                "data", Map.of("knowledge", Map.of("references", List.of(Map.of("chunkId", id, "excerpt", "仅限原页的片段")))));
    }

    private IamSession access() {
        var tenant = new IamSession.Tenant(1, "test", "模拟租户");
        var shop = new IamSession.Shop(11, 1, "shop", "模拟店铺");
        return new IamSession(7, "tester", "测试用户", List.of(tenant), tenant, List.of(shop), shop, List.of(),
                Set.of(IamSession.DASHBOARD_READ, BusinessQueries.INVENTORY_READ, KnowledgeQueries.READ));
    }
}
