package com.bizagent.agent.governance;

import com.bizagent.agent.config.AssistantModels;
import com.bizagent.agent.config.AssistantModels.Capability;
import com.bizagent.agent.config.AssistantModels.Entry;
import com.bizagent.agent.config.AssistantModels.Spec;
import com.bizagent.agent.dto.AgentAnswer.Focus;
import com.bizagent.agent.dto.ConversationViews.HistoryTurn;
import com.bizagent.agent.dto.ConversationViews.RecentHistory;
import com.bizagent.agent.dto.ConversationViews.TurnContext;
import com.bizagent.agent.mapper.GovernanceMapper;
import com.bizagent.agent.mapper.GovernanceMapper.Policy;
import com.bizagent.common.telemetry.AiTelemetry.Context;
import io.agentscope.core.model.Model;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 验证结构路由与硬能力约束、计量逻辑的独立性。 */
class ModelRouterTest {
    private final AssistantModels catalog = mock(AssistantModels.class);
    private final GovernanceMapper db = mock(GovernanceMapper.class);
    private final ModelJournal journal = mock(ModelJournal.class);
    private final ModelRouter router = new ModelRouter(catalog, db, journal);
    private final Entry small = entry("small", true, 1, "large");
    private final Entry large = entry("large", true, 2, "small");
    private final Context context = Context.standalone(1, 11);

    @BeforeEach
    void configure() {
        when(catalog.entry("small")).thenReturn(small);
        when(catalog.entry("large")).thenReturn(large);
        when(catalog.entries()).thenReturn(List.of(small, large));
        when(catalog.preferred()).thenReturn("small");
        when(journal.affordable(eq(context), any(), anyInt())).thenReturn(true);
    }

    @Test
    void fixedDefaultUsesPriorityModelEvenForFollowup() {
        var plan = router.pick(context, true, "改成表格", new TurnContext("SKU-A", 7, Focus.CONTRIBUTION));
        assertEquals(ModelRouter.Mode.FIXED, plan.explanation().mode());
        assertEquals(small, plan.primary());
        assertEquals(large, plan.fallback());
    }

    @Test
    void autoUsesKnownHistoryInsteadOfKeywords() {
        when(db.policy(1)).thenReturn(new Policy("AUTO", "small"));
        assertTrue(router.policy(1).autoExperimental());
        assertEquals(small, router.pick(context, true, "分析、库存、补货", TurnContext.EMPTY).primary());
        assertEquals(large, router.pick(context, true, "改成表格", new TurnContext("SKU-A", 7, Focus.CONTRIBUTION)).primary());
    }

    @Test
    void includesHistoryInRouteBudgetBeforeTheRequestCanBeSent() {
        String question = "继续";
        int baseline = router.pick(context, true, question, TurnContext.EMPTY).explanation().inputBound();
        var history = new RecentHistory(List.of(new HistoryTurn("库存", "20 件")), Set.of(), List.of());
        var memory = new TurnContext(null, null, null, null, history);
        when(journal.affordable(eq(context), any(), intThat(input -> input <= baseline))).thenReturn(true);
        when(journal.affordable(eq(context), any(), intThat(input -> input > baseline))).thenReturn(false);

        var route = router.pick(context, true, question, memory);

        assertEquals(baseline + 12, route.explanation().inputBound());
        assertNull(route.primary());
        assertTrue(route.blockedByBudget());
    }

    @Test
    void incapableOrOverBudgetModelIsNeverAValidFallback() {
        var unsafe = entry("large", false, 2, "small");
        when(catalog.entries()).thenReturn(List.of(small, unsafe));
        when(catalog.entry("large")).thenReturn(unsafe);
        when(journal.affordable(eq(context), eq(small.spec()), anyInt())).thenReturn(false);
        var route = router.pick(context, true, "看销量", TurnContext.EMPTY);
        assertNull(route.primary());
        assertNull(route.fallback());
        assertTrue(route.blockedByBudget());
        assertEquals(List.of("BUDGET_EXCEEDED", "REQUIRED_CAPABILITY"), route.explanation().candidates().stream()
                .map(ModelRouter.Candidate::reason).toList());
    }

    @Test
    void cacheDiscountAndStagePricesUseCorrectUnits() {
        assertEquals(new BigDecimal("0.0186000000"), ModelRate.deepSeek().estimate(100_000, 15_000, 100_000));
        assertEquals(new BigDecimal("2.9360000000"), ModelRate.qwen(true).estimate(1_000_000, 0, 0));
        assertEquals("CNY", ModelRate.qwen(false).currency());
        assertEquals("USD", ModelRate.deepSeek().currency());
    }

    private Entry entry(String key, boolean tools, int capacity, String alternate) {
        return new Entry(new Spec(key, "CONTROLLED", key, null, new Capability(tools, true, false), 32768, 20,
                true, capacity, alternate, true, capacity, ModelRate.fixture(capacity == 2), true), mock(Model.class), null);
    }
}
