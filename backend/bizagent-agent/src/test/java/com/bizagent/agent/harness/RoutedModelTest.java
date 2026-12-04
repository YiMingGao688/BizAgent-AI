package com.bizagent.agent.harness;

import com.bizagent.agent.config.AssistantModels;
import com.bizagent.agent.config.AssistantModels.Capability;
import com.bizagent.agent.config.AssistantModels.Entry;
import com.bizagent.agent.config.AssistantModels.Spec;
import com.bizagent.agent.governance.ModelJournal;
import com.bizagent.agent.governance.ModelRate;
import com.bizagent.agent.governance.ModelRouter;
import com.bizagent.agent.dto.ConversationViews.TurnContext;
import com.bizagent.agent.mapper.GovernanceMapper;
import com.bizagent.common.telemetry.AiTelemetry;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultMessage;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.transport.HttpTransportException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 用 SDK Model 替身验证重试上限、保护边界和计量。替身从不访问供应商。 */
class RoutedModelTest {
    private final ModelRouter router = mock(ModelRouter.class);
    private final ModelJournal journal = mock(ModelJournal.class);
    private final BusinessTurn turn = mock(BusinessTurn.class);
    private final AiTelemetry.Ticket primaryBill = mock(AiTelemetry.Ticket.class);
    private final AiTelemetry.Ticket fallbackBill = mock(AiTelemetry.Ticket.class);
    private final Model primary = mock(Model.class);
    private final Model fallback = mock(Model.class);
    private final AiTelemetry.Context trace = AiTelemetry.Context.standalone(1, 11);
    private final RoutedModel routed = new RoutedModel(router, journal, turn, slot("primary", primary), slot("fallback", fallback));

    @BeforeEach
    void configure() {
        when(turn.trace()).thenReturn(trace);
        when(turn.modelCalls()).thenReturn(1);
        when(turn.reject(any())).thenAnswer(invocation -> new AssistantFailure(invocation.getArgument(0)));
        when(journal.reserve(eq(trace), eq(AiTelemetry.Kind.CHAT), eq("primary"), anyInt(), eq(1024))).thenReturn(primaryBill);
        when(journal.reserve(eq(trace), eq(AiTelemetry.Kind.CHAT), eq("fallback"), anyInt(), eq(1024))).thenReturn(fallbackBill);
        when(journal.affordable(eq(trace), any(), anyInt())).thenReturn(true);
        when(fallback.stream(anyList(), anyList(), isNull())).thenReturn(Flux.just(ChatResponse.builder()
                .usage(ChatUsage.builder().inputTokens(80).outputTokens(20).cachedTokens(6).build()).build()));
    }

    @ParameterizedTest
    @ValueSource(ints = {429, 500, 503})
    void switchesExactlyOnceOnFirstTransportFailure(int code) {
        when(primary.stream(anyList(), anyList(), isNull())).thenReturn(Flux.error(new HttpTransportException("stub", code, "unsafe-body")));
        assertEquals(80, call(List.of()).getUsage().getInputTokens());
        verify(primary, times(1)).stream(anyList(), anyList(), isNull());
        verify(fallback, times(1)).stream(anyList(), anyList(), isNull());
        verify(primaryBill).finish(null, "FAILED", "HTTP_" + code);
        verify(fallbackBill).finish(new AiTelemetry.Tokens(80, 20, 6), "OK", null);
        verify(journal).stage(eq(trace), eq("FALLBACK"), eq("fallback"), any(), eq("OK"), eq("HTTP_" + code));
        assertEquals("fallback", routed.state().name());
    }

    @Test
    void timeoutDoesNotAttemptThirdProvider() {
        when(primary.stream(anyList(), anyList(), isNull())).thenReturn(Flux.error(new TimeoutException()));
        when(fallback.stream(anyList(), anyList(), isNull())).thenReturn(Flux.error(new TimeoutException()));
        assertEquals(AssistantFailure.Reason.TIMED_OUT, assertThrows(AssistantFailure.class, () -> call(List.of())).reason());
        verify(primary, times(1)).stream(anyList(), anyList(), isNull());
        verify(fallback, times(1)).stream(anyList(), anyList(), isNull());
    }

    @Test
    void partialResponseAndToolResultPreventSwitch() {
        when(primary.stream(anyList(), anyList(), isNull())).thenReturn(Flux.concat(
                Flux.just(ChatResponse.builder().build()), Flux.error(new TimeoutException())));
        assertThrows(AssistantFailure.class, () -> call(List.of()));
        when(primary.stream(anyList(), anyList(), isNull())).thenReturn(Flux.error(new TimeoutException()));
        var historyWithTool = List.<Msg>of(new ToolResultMessage(ToolResultBlock.text("fixture")));
        assertThrows(AssistantFailure.class, () -> call(historyWithTool));
        verifyNoInteractions(fallback);
    }

    @Test
    void protocolFailureOrMissingBudgetNeverRunsAnotherModel() {
        when(primary.stream(anyList(), anyList(), isNull())).thenReturn(Flux.error(new IllegalStateException("tool protocol")));
        assertEquals(AssistantFailure.Reason.MODEL_UNAVAILABLE, assertThrows(AssistantFailure.class, () -> call(List.of())).reason());
        when(journal.reserve(eq(trace), eq(AiTelemetry.Kind.CHAT), anyString(), anyInt(), eq(1024)))
                .thenThrow(new AiTelemetry.BudgetExceeded());
        when(journal.affordable(eq(trace), any(), anyInt())).thenReturn(false);
        assertEquals(AssistantFailure.Reason.MODEL_BUDGET_EXCEEDED, assertThrows(AssistantFailure.class, () -> call(List.of())).reason());
        verify(primary, times(1)).stream(anyList(), anyList(), isNull());
        verifyNoInteractions(fallback);
    }

    @Test
    void layoutRepairUsesOnlySelectedProviderAndRecordsUsage() {
        when(primary.stream(anyList(), eq(List.of()), isNull())).thenReturn(Flux.just(ChatResponse.builder()
                .usage(ChatUsage.builder().inputTokens(321).outputTokens(26).build()).build()));
        assertNotNull(routed.streamLayoutRepair(List.of(), null).last().block(Duration.ofSeconds(2)));
        verify(primaryBill).finish(new AiTelemetry.Tokens(321, 26, 0), "OK", null);
        when(primary.stream(anyList(), eq(List.of()), isNull())).thenReturn(Flux.error(
                new HttpTransportException("fixture", 429, "unsafe-body")));
        assertThrows(HttpTransportException.class, () -> routed.streamLayoutRepair(List.of(), null).last().block(Duration.ofSeconds(2)));
        verifyNoInteractions(fallback);
    }

    @Test
    void missingUsageAndMissingCacheStayUnknown() {
        assertNull(RoutedModel.tokens(null, false));
        var usage = ChatUsage.builder().inputTokens(50).outputTokens(10).build();
        assertEquals(new AiTelemetry.Tokens(50, 10, null), RoutedModel.tokens(usage, false));
        assertEquals(new AiTelemetry.Tokens(50, 10, 0), RoutedModel.tokens(usage, true));
    }

    @ParameterizedTest
    @CsvSource({"FIXED,low,low", "FIXED,high,high", "AUTO,low,low"})
    void frozenTransportCaseRecoversAcrossThreePolicies(String mode, String preferred, String expectedFirst) throws Exception {
        var db = mock(GovernanceMapper.class);
        var catalog = mock(AssistantModels.class);
        var low = fixture("low", "high", 1);
        var high = fixture("high", "low", 2);
        when(catalog.entries()).thenReturn(List.of(low, high));
        when(catalog.entry("low")).thenReturn(low);
        when(catalog.entry("high")).thenReturn(high);
        when(db.policy(1)).thenReturn(new GovernanceMapper.Policy(mode, preferred));
        var constructor = ModelRouter.class.getDeclaredConstructor(AssistantModels.class, GovernanceMapper.class, ModelJournal.class);
        var policyRouter = org.springframework.beans.BeanUtils.instantiateClass(constructor, catalog, db, journal);
        var plan = policyRouter.pick(trace, true, "SKU-A 还有多少可售库存？", TurnContext.EMPTY);
        assertEquals(expectedFirst, plan.primary().spec().key());
        var error = new HttpTransportException("fixture", 503, "not exposed");
        when(plan.primary().model().stream(anyList(), anyList(), isNull())).thenReturn(Flux.error(error));
        when(plan.fallback().model().stream(anyList(), anyList(), isNull())).thenReturn(Flux.just(ChatResponse.builder().build()));
        when(journal.reserve(eq(trace), eq(AiTelemetry.Kind.CHAT), eq(plan.primary().spec().key()), anyInt(), eq(1024))).thenReturn(primaryBill);
        when(journal.reserve(eq(trace), eq(AiTelemetry.Kind.CHAT), eq(plan.fallback().spec().key()), anyInt(), eq(1024))).thenReturn(fallbackBill);
        var tested = new RoutedModel(policyRouter, journal, turn, plan);
        assertNotNull(tested.stream(List.of(), List.of(), null).last().block(Duration.ofSeconds(2)));
        verify(plan.primary().model(), times(1)).stream(anyList(), anyList(), isNull());
        verify(plan.fallback().model(), times(1)).stream(anyList(), anyList(), isNull());
        assertEquals(plan.fallback().spec().modelId(), tested.state().name());
    }

    private ChatResponse call(List<Msg> messages) {
        return routed.stream(messages, List.of(), null).last().block(Duration.ofSeconds(2));
    }

    private Entry slot(String key, Model model) {
        return new Entry(new Spec(key, "CONTROLLED", key, null, new Capability(true, true, true),
                32_768, 1, true, 1, "", true, 1, ModelRate.fixture(false), true), model, null);
    }

    private Entry fixture(String key, String alternate, int capacity) {
        return new Entry(new Spec(key, "CONTROLLED", key, null, new Capability(true, true, false),
                32_768, 1, true, capacity, alternate, true, capacity, ModelRate.fixture(capacity == 2), true), mock(Model.class), null);
    }
}
