package com.bizagent.agent.harness;

import com.bizagent.agent.dto.AgentAnswer.ModelState;
import com.bizagent.agent.dto.ConversationViews.ToolStep;
import com.bizagent.agent.dto.ConversationViews.TurnContext;
import com.bizagent.business.api.query.BusinessQueries;
import com.bizagent.business.api.query.DashboardSnapshot.DateRange;
import com.bizagent.iam.api.IamSession;
import io.agentscope.core.model.ExecutionConfig;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.transport.HttpRequest;
import io.agentscope.core.model.transport.HttpResponse;
import io.agentscope.core.model.transport.HttpTransport;
import io.agentscope.extensions.model.dashscope.DashScopeChatModel;
import io.agentscope.extensions.model.dashscope.EndpointType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import reactor.core.publisher.Flux;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static com.bizagent.agent.harness.AssistantFailure.Reason.REJECTED_TOOL;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 用 DashScope 2.0.5 的原生 formatter、解析器和 Harness 复现，只替换 HTTP 传输及业务查询。 */
@EnabledIfSystemProperty(named = "bizagent.ai.tool-diagnostics", matches = "true")
@ExtendWith(OutputCaptureExtension.class)
class BusinessHarnessToolProtocolTest {
    private static final String TOOL = "querySalesStatistics";
    private static final String ID = "private-call-id-fixture";
    private static final String UNRELATED_ID = "private-unrelated-id-fixture";
    private static final String SENSITIVE_VALUE = "private-parameter-value-fixture";
    private static final String SENSITIVE_FIELD = "private-unapproved-field-fixture";
    private static final String KEY = "private-offline-credential-fixture";
    private static final ModelState STATE = new ModelState("DASHSCOPE", "qwen4-max");
    private final JsonMapper json = JsonMapper.builder().build();
    private final BusinessQueries queries = mock(BusinessQueries.class);
    private final BusinessHarness harness = new BusinessHarness(queries, json, Duration.ofSeconds(15));
    private final List<ToolStep> steps = new ArrayList<>();
    private final IamSession actor = actor();
    private final BusinessTurn turn = new BusinessTurn(actor, () -> actor, UUID.randomUUID().toString(),
            TurnContext.EMPTY, steps::add, null);

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void legalContinuationSurvivesAdapterAggregationAndRunsOneBusinessRead(boolean carryId, CapturedOutput output) {
        when(queries.statistics(actor, BusinessQueries.SIMULATED_ANALYSIS_DATE, 7)).thenReturn(sales());
        var origin = new FakeTransport(
                Flux.just(call(ID, TOOL, "{\"days\":", null), call(carryId ? ID : "", null, "7}", "tool_calls")),
                finishAnswer());
        var answer = harness.run(turn, "请用柱状图比较最近七天和对照期的支付销量。", model(origin, true), STATE, () -> true);
        verify(queries).statistics(actor, BusinessQueries.SIMULATED_ANALYSIS_DATE, 7);
        assertEquals(2, origin.calls.get());
        assertEquals(List.of(new ToolStep(1, TOOL, false), new ToolStep(1, TOOL, true)), steps);
        assertEquals("bar", answer.ui().nodes().getFirst().type());
        assertEquals("periodUnits", answer.ui().nodes().getFirst().view());
        assertEquals(840, ((com.bizagent.agent.dto.AgentAnswer.Statistics) answer.evidence().getFirst().data()).statistics().current().units());
        assertTrue(has(output, "WIRE_TOOL", carryId ? "EXPLICIT_CONTINUATION" : "IMPLICIT_CONTINUATION"));
        assertTrue(has(output, "SDK_ACCUMULATING", "\"call\":\"c1\""));
        assertTrue(has(output, "SDK_AGGREGATED", "\"days\":\"INTEGER\""));
        assertTrue(has(output, "APP_TOOL_USE", "\"call\":\"c1\""));
        assertTrue(has(output, "BUSINESS_ENTER", "\"call\":\"c1\""));
        assertTrue(has(output, "SDK_RESULT_END", "\"state\":\"SUCCESS\""));
        assertWireCorrelation(output);
        assertRedacted(output);
    }

    @ParameterizedTest
    @CsvSource({"type,STRING", "extra,\"otherFields\":1", "truncated,\"malformed\":true"})
    void sdkRefusesBeforeTheBusinessTool(String kind, String expected, CapturedOutput output) {
        String args = switch (kind) {
            case "type" -> "{\"days\":\"" + SENSITIVE_VALUE + "\"}";
            case "extra" -> "{\"days\":7,\"" + SENSITIVE_FIELD + "\":\"" + SENSITIVE_VALUE + "\"}";
            default -> "{\"days\":";
        };
        var origin = new FakeTransport(Flux.just(call(ID, TOOL, args, "tool_calls")));
        assertFailure(origin, true);
        assertTrue(has(output, "SDK_TOOL_START", TOOL));
        assertTrue(has(output, "SDK_AGGREGATED", "\"call\":\"c1\""));
        assertTrue(has(output, "SDK_RESULT_END", "\"adapterEntered\":false"));
        assertTrue(has(output, "SDK_RESULT_END", "\"state\":\"ERROR\""));
        assertTrue(has(output, "SDK_RESULT_END", "BEFORE_ADAPTER_ENTRY"));
        assertTrue(has(output, "SDK_RESULT_END", "truncated".equals(kind) ? "SDK_MARKED_MALFORMED" : "SCHEMA_REJECTED"));
        assertTrue(has(output, "SDK_AGGREGATED", expected));
        assertTrue(has(output, "WIRE_END", "ON_COMPLETE"));
        assertFalse(has(output, "BUSINESS_ENTER", TOOL));
        assertWireCorrelation(output);
        assertRedacted(output);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void qwen4EmptyContinuationBeforeFinishDoesNotChangeBusinessArguments(boolean carryId, CapturedOutput output) {
        when(queries.statistics(actor, BusinessQueries.SIMULATED_ANALYSIS_DATE, 7)).thenReturn(sales());
        var origin = new FakeTransport(Flux.just(call(ID, TOOL, "", "null"),
                call("", null, "{\"days\": 7", "null"), call("", null, "}", "null"),
                call(carryId ? ID : "", null, "", "null"), envelope("tool_calls").toString()), finishAnswer());
        var answer = harness.run(turn, "比较最近七天支付销量", model(origin, true), STATE, () -> true);
        verify(queries).statistics(actor, BusinessQueries.SIMULATED_ANALYSIS_DATE, 7);
        verifyNoMoreInteractions(queries);
        assertEquals(List.of(new ToolStep(1, TOOL, false), new ToolStep(1, TOOL, true)), steps);
        var fact = (com.bizagent.agent.dto.AgentAnswer.Statistics) answer.evidence().getFirst().data();
        assertEquals(840, fact.statistics().current().units());
        assertEquals(1000, fact.statistics().previous().units());
        assertTrue(has(output, "APP_FRAGMENT_CHECK", "EMPTY_CONTINUATION_NO_OP"));
        assertTrue(has(output, "SDK_RESULT_END", "\"state\":\"SUCCESS\""));
        assertRedacted(output);
    }

    @ParameterizedTest
    @CsvSource({"wrongId,ID_NOT_DECLARED", "wrongIdEmpty,ID_NOT_DECLARED", "orphan,NO_DECLARED_CALL",
            "orphanEmpty,NO_DECLARED_CALL", "long,FRAGMENT_TOO_LONG"})
    void unknownOrUnsafeStreamContinuationStillFailsTheHarnessGuard(String variant, String reason, CapturedOutput output) {
        boolean orphan = variant.startsWith("orphan");
        String id = variant.startsWith("wrongId") ? UNRELATED_ID : "";
        String fragment = variant.endsWith("Empty") ? "" : "long".equals(variant) ? SENSITIVE_VALUE.repeat(150) : "7}";
        String tail = call(id, null, fragment, "tool_calls");
        var origin = new FakeTransport(orphan ? Flux.just(tail) : Flux.just(call(ID, TOOL, "{\"days\":", null), tail));
        assertFailure(origin, true);
        assertEquals(orphan ? List.of() : List.of(new ToolStep(1, TOOL, false)), steps);
        assertTrue(has(output, "SDK_DECODED", "__fragment__"));
        assertTrue(has(output, "APP_FRAGMENT_CHECK", reason));
        assertTrue(has(output, "REJECT_BRANCH", "TOOL_NOT_APPROVED"));
        assertTrue(has(output, "WIRE_END", "CANCEL"));
        assertFalse(has(output, "ADAPTER_ENTER", TOOL));
        assertFalse(has(output, "SDK_RESULT_END", TOOL));
        assertWireCorrelation(output);
        assertRedacted(output);
    }

    @Test
    void emptyContinuationDoesNotMakeIncompleteArgumentsUsable(CapturedOutput output) {
        var origin = new FakeTransport(Flux.just(call(ID, TOOL, "{\"days\":", null),
                call("", null, "", "null"), envelope("tool_calls").toString()));
        assertFailure(origin, true);
        assertTrue(has(output, "APP_FRAGMENT_CHECK", "EMPTY_CONTINUATION_NO_OP"));
        assertTrue(has(output, "SDK_RESULT_END", "SDK_MARKED_MALFORMED", "\"state\":\"ERROR\""));
        assertFalse(has(output, "ADAPTER_ENTER", TOOL));
    }

    @Test
    void missingIdWithMultipleDeclaredCallsDoesNotQualifyAsAnEmptyNoOp(CapturedOutput output) {
        var origin = new FakeTransport(Flux.just(call(ID, TOOL, "{\"days\":7}", null),
                call(UNRELATED_ID, TOOL, "{\"days\":7}", null), call("", null, "", "null"),
                envelope("tool_calls").toString()));
        assertFailure(origin, true);
        assertTrue(has(output, "APP_FRAGMENT_CHECK", "\"decision\":\"EMPTY_FRAGMENT\""));
        assertFalse(has(output, "APP_FRAGMENT_CHECK", "EMPTY_CONTINUATION_NO_OP"));
        assertFalse(has(output, "ADAPTER_ENTER", TOOL));
    }

    @ParameterizedTest
    @CsvSource(value = {"{\"days\":7,\"days\":8}|DUPLICATE_FIELD",
            "{\"days\":7.0}|EXPECTED_INTEGER"}, delimiter = '|')
    void applicationValidatesRawArgumentsAfterSdkSchemaPasses(String arguments, String reason, CapturedOutput output) {
        var origin = new FakeTransport(Flux.just(call(ID, TOOL, arguments, "tool_calls")));
        assertFailure(origin, true);
        assertTrue(has(output, "ADAPTER_ENTER", TOOL));
        assertTrue(has(output, "APP_ARGUMENT_REJECT", reason));
        assertTrue(has(output, "APP_ARGUMENT_REJECT", "\"field\":\"days\""));
        assertTrue(has(output, "SDK_RESULT_END", "\"adapterEntered\":true"));
        assertTrue(has(output, "SDK_RESULT_END", "SCHEMA_OK"));
        assertFalse(has(output, "BUSINESS_ENTER", TOOL));
        assertRedacted(output);
    }

    @Test
    void nonStreamingComparisonUsesTheSameAdapterAndRejectsTheSameBadType(CapturedOutput output) {
        var origin = new FakeTransport(call(ID, TOOL, "{\"days\":\"" + SENSITIVE_VALUE + "\"}", "tool_calls"));
        assertFailure(origin, false);
        assertTrue(has(output, "WIRE_END", "SYNC_HTTP_200"));
        assertTrue(has(output, "SDK_RESULT_END", "SCHEMA_REJECTED"));
        assertFalse(has(output, "ADAPTER_ENTER", TOOL));
        assertRedacted(output);
    }

    @Test
    void crossRoundProviderIdReuseIsVisibleAndCannotExceedTheCallReservation(CapturedOutput output) {
        when(queries.statistics(actor, BusinessQueries.SIMULATED_ANALYSIS_DATE, 7)).thenReturn(sales());
        var origin = new FakeTransport(Flux.just(call(ID, TOOL, "{\"days\":7}", "tool_calls")),
                Flux.just(call(ID, TOOL, "{\"days\":\"" + SENSITIVE_VALUE + "\"}", "tool_calls")));
        assertEquals(AssistantFailure.Reason.MODEL_UNAVAILABLE, assertThrows(AssistantFailure.class,
                () -> harness.run(turn, "比较最近七天支付销量", model(origin, true), STATE,
                        () -> turn.modelCalls() <= 2)).reason());
        assertEquals(2, origin.calls.get());
        assertEquals(3, turn.modelCalls(), "SDK attempts to continue, but the third request is refused before transport");
        verify(queries).statistics(actor, BusinessQueries.SIMULATED_ANALYSIS_DATE, 7);
        verifyNoMoreInteractions(queries);
        assertTrue(has(output, "WIRE_TOOL", "\"round\":2", "\"call\":\"c1\"", "\"priorDeclarationRound\":1"));
        assertTrue(has(output, "SDK_RESULT_END", "\"round\":1", "\"state\":\"SUCCESS\"", "\"adapterEntered\":true"));
        assertFalse(has(output, "ADAPTER_ENTER", "\"round\":2"));
        assertFalse(has(output, "SDK_RESULT_END", "\"round\":2"));
        assertRedacted(output);
    }

    @Test
    void malformedProviderFrameAndUnknownToolDropUnsafeStrings(CapturedOutput output) {
        var origin = new FakeTransport(Flux.just("{private-malformed-sse-fixture " + SENSITIVE_VALUE,
                call(ID, SENSITIVE_FIELD, "{\"days\":7}", "tool_calls")));
        assertFailure(origin, true);
        assertTrue(has(output, "WIRE_UNPARSEABLE", "\"frame\":1"));
        assertTrue(has(output, "WIRE_TOOL", "\"tool\":\"REDACTED\""));
        assertTrue(has(output, "REJECT_BRANCH", "TOOL_NOT_APPROVED"));
        assertRedacted(output);
        assertFalse(output.getAll().contains("private-malformed-sse-fixture"));
    }

    private void assertFailure(FakeTransport wire, boolean stream) {
        assertEquals(REJECTED_TOOL, assertThrows(AssistantFailure.class,
                () -> harness.run(turn, "比较最近七天支付销量", model(wire, stream), STATE, () -> true)).reason());
        assertEquals(1, wire.calls.get());
        assertTrue(turn.evidence().isEmpty());
        verifyNoInteractions(queries);
    }

    private DashScopeChatModel model(FakeTransport transport, boolean stream) {
        return DashScopeChatModel.builder().apiKey(KEY).modelName(STATE.name()).enableThinking(false)
                .baseUrl("https://offline-fixture.invalid").endpointType(EndpointType.MULTIMODAL).stream(stream)
                .httpTransport(ToolProtocolTrace.observeDashScope(transport))
                .defaultOptions(GenerateOptions.builder().maxTokens(1024)
                        .executionConfig(ExecutionConfig.builder().maxAttempts(1).build()).build()).build();
    }

    private String call(String id, String name, String arguments, String finish) {
        var root = envelope(finish);
        var message = (tools.jackson.databind.node.ObjectNode) root.path("output").path("choices").path(0).path("message");
        var tool = message.putArray("tool_calls").addObject().put("type", "function").put("index", 0);
        if (id != null) tool.put("id", id);
        var function = tool.putObject("function");
        if (name != null) function.put("name", name);
        function.put("arguments", arguments);
        return root.toString();
    }

    private Flux<String> finishAnswer() {
        var root = envelope("stop");
        ((tools.jackson.databind.node.ArrayNode) root.path("output").path("choices").path(0).path("message").path("content"))
                .addObject().put("text", """
                        {"focus":"UNITS","evidence":[],"ui":{"version":2,"nodes":[{"widget":"periodUnits.bar"}]}}
                        """.strip());
        return Flux.just(root.toString());
    }

    private tools.jackson.databind.node.ObjectNode envelope(String finish) {
        var root = json.createObjectNode();
        root.put("request_id", "offline-provider-request");
        root.putObject("usage").put("input_tokens", 20).put("output_tokens", 3);
        var choice = root.putObject("output").putArray("choices").addObject().put("finish_reason", finish);
        choice.putObject("message").put("role", "assistant").putArray("content");
        return root;
    }

    private static boolean has(CapturedOutput output, String phase, String... details) {
        return output.getAll().lines().anyMatch(line -> line.contains("TOOL_PROTOCOL")
                && line.contains("phase=" + phase + " ") && java.util.Arrays.stream(details).allMatch(line::contains));
    }

    private void assertWireCorrelation(CapturedOutput output) {
        assertTrue(output.getAll().lines().anyMatch(line -> line.contains("trace=" + turn.requestId() + " phase=WIRE_TOOL")));
    }

    private void assertRedacted(CapturedOutput output) {
        for (String sentinel : List.of(ID, UNRELATED_ID, SENSITIVE_VALUE, SENSITIVE_FIELD, KEY)) {
            assertFalse(output.getAll().contains(sentinel), "Unsafe value reached a diagnostic log");
        }
    }

    private static IamSession actor() {
        var tenant = new IamSession.Tenant(1, "sample", "测试租户");
        var shop = new IamSession.Shop(11, 1, "sample", "测试店铺");
        return new IamSession(7, "tester", "测试用户", List.of(tenant), tenant, List.of(shop), shop,
                List.of(), Set.of(IamSession.DASHBOARD_READ));
    }

    private static BusinessQueries.SalesSummary sales() {
        var day = BusinessQueries.SIMULATED_ANALYSIS_DATE;
        var current = new DateRange(day.minusDays(7), day.minusDays(1));
        var previous = new DateRange(day.minusDays(14), day.minusDays(8));
        return new BusinessQueries.SalesSummary(day, current, previous,
                new BusinessQueries.Totals(BigDecimal.valueOf(35516), 168, 840, 157),
                new BusinessQueries.Totals(BigDecimal.valueOf(40500), 168, 1000, 157), -160L,
                BigDecimal.valueOf(-16), List.of(), List.of());
    }

    /** 任何意外出站或第二次自动重试都由有限替身响应立即暴露。 */
    private static final class FakeTransport implements HttpTransport {
        private final List<Flux<String>> responses;
        private final String syncBody;
        private final AtomicInteger calls = new AtomicInteger();

        private FakeTransport(Flux<String> response) { this.responses = List.of(response); this.syncBody = null; }
        private FakeTransport(Flux<String> first, Flux<String> second) { this.responses = List.of(first, second); this.syncBody = null; }
        private FakeTransport(String syncBody) { this.responses = List.of(); this.syncBody = syncBody; }

        @Override public Flux<String> stream(HttpRequest request) {
            assertTrue(request.getUrl().endsWith("/multimodal-generation/generation"));
            return responses.get(calls.getAndIncrement());
        }

        @Override public HttpResponse execute(HttpRequest request) {
            assertNotNull(syncBody);
            assertEquals(0, calls.getAndIncrement());
            return HttpResponse.builder().statusCode(200).body(syncBody).build();
        }

        @Override public void close() {}
    }
}
