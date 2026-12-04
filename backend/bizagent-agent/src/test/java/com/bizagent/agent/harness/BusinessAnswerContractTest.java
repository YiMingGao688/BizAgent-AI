package com.bizagent.agent.harness;

import com.bizagent.agent.dto.AgentAnswer.Focus;
import io.agentscope.core.formatter.JsonSchema;
import io.agentscope.core.formatter.ResponseFormat;
import io.agentscope.core.message.UserMessage;
import io.agentscope.core.model.ExecutionConfig;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.model.transport.HttpRequest;
import io.agentscope.core.model.transport.HttpTransport;
import io.agentscope.extensions.model.dashscope.DashScopeChatModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** 离线确认业务分类、证据协议与供应商 SDK 请求边界。 */
class BusinessAnswerContractTest {
    private static final Set<String> TOOLS = Arrays.stream(BusinessTool.Kind.values()).map(tool -> tool.name)
            .collect(Collectors.toUnmodifiableSet());

    @Test
    void generatesOneCatalogForPromptAndSchemaWithAuthorizedTools() {
        var schema = BusinessAnswerContract.STRICT_JSON.readTree(
                BusinessAnswerContract.STRICT_JSON.writeValueAsString(BusinessAnswerContract.schema(TOOLS)));
        var scopes = schema.path("properties").path("focus").path("enum");
        assertEquals(Focus.values().length, scopes.size());
        for (Focus focus : Focus.values()) {
            assertEquals(focus.name(), scopes.get(focus.ordinal()).asString());
            assertTrue(BusinessAnswerContract.instructions(TOOLS).contains(focus.name() + " = "));
        }
        assertTrue(schema.path("properties").path("ui").path("properties").path("nodes")
                .path("items").path("oneOf").get(0).path("properties").path("widget").path("enum")
                .valueStream().anyMatch(value -> value.asString().equals("periodUnits.table")));
        String prompt = BusinessAnswerContract.instructions(Set.of("querySalesStatistics"));
        assertTrue(prompt.contains("UNITS = 支付件数，含两期总销量对比"));
        assertFalse(prompt.contains("OVERVIEW = "));
        assertFalse(prompt.contains("REPLENISHMENT = "));
        assertEquals(Set.of("querySalesStatistics"), BusinessAnswerContract.rule(Focus.UNITS).required());
    }

    @ParameterizedTest
    @CsvSource({"COMPARISON,COMPARISON", "Sales-Comparison,Sales-Comparison", "fixture-token-aa46321,REDACTED",
            "敏感企业文档,REDACTED", "invented_customer,REDACTED"})
    void reportsOnlySafeFocusWordsWithBusinessAndLayoutVersions(String supplied, String observed) {
        var rejection = assertThrows(BusinessAnswerContract.Rejected.class, () -> BusinessAnswerContract.read(
                "{\"focus\":\"" + supplied + "\",\"evidence\":[],\"ui\":{\"version\":2,\"nodes\":[]}}"));
        assertEquals("UNKNOWN_FOCUS", rejection.getMessage());
        assertEquals("$.focus", rejection.path());
        assertEquals(observed, rejection.focus());
        assertEquals("2", rejection.layoutVersion());
        assertEquals("bizagent.answer.v1", BusinessAnswerContract.VERSION);
    }

    @Test
    void distinguishesMalformedShapeAndUnknownFieldsWithoutLoggingTheirText() {
        var evidence = assertThrows(BusinessAnswerContract.Rejected.class, () -> BusinessAnswerContract.read(
                "{\"focus\":\"UNITS\",\"evidence\":\"fixture-sensitive\",\"ui\":{\"version\":\"export-secret\"}}"));
        assertEquals("RESULT_FIELDS", evidence.getMessage());
        assertEquals("$.evidence", evidence.path());
        assertEquals("INVALID", evidence.layoutVersion());
        var field = assertThrows(BusinessAnswerContract.Rejected.class, () -> BusinessAnswerContract.read(
                "{\"focus\":\"UNITS\",\"evidence\":[],\"private-system-field\":\"secret\"}"));
        assertEquals("$", field.path());
        assertEquals("UNITS", field.focus());
        var malformed = assertThrows(BusinessAnswerContract.Rejected.class, () -> BusinessAnswerContract.read(
                "{\"focus\":\"UNITS\",\"focus\":\"OVERVIEW\",\"evidence\":[]}"));
        assertEquals("INVALID_JSON", malformed.getMessage());
        assertEquals("$", malformed.path());
    }

    @ParameterizedTest
    @ValueSource(strings = {"default", "json_object", "json_schema"})
    void capturesDashScopeNativeStreamingOptionsWithoutNetworking(String variant) {
        var transport = mock(HttpTransport.class);
        var captured = new AtomicReference<HttpRequest>();
        when(transport.stream(any())).thenAnswer(request -> {
            assertNull(captured.getAndSet(request.getArgument(0)));
            return Flux.empty();
        });
        var model = DashScopeChatModel.builder().apiKey("offline-fixture")
                .modelName("qwen-plus").enableThinking(false).stream(true).httpTransport(transport).build();
        var options = GenerateOptions.builder().executionConfig(ExecutionConfig.builder()
                .maxAttempts(1).timeout(Duration.ofSeconds(5)).build());
        switch (variant) {
            case "json_object" -> options.responseFormat(ResponseFormat.jsonObject());
            case "json_schema" -> options.responseFormat(ResponseFormat.jsonSchema(JsonSchema.builder()
                    .name("business_answer").strict(true).schema(BusinessAnswerContract.schema(TOOLS)).build()));
            default -> { }
        }
        var tool = ToolSchema.builder().name("querySalesStatistics").description("离线测试统计工具")
                .parameters(Map.of("type", "object", "properties", Map.of())).build();
        model.stream(List.of(new UserMessage("请返回 JSON。")), List.of(tool), options.build()).then().block(Duration.ofSeconds(6));
        var request = captured.get();
        assertNotNull(request);
        assertEquals("POST", request.getMethod());
        var parameters = BusinessAnswerContract.STRICT_JSON.readTree(request.getBody()).path("parameters");
        assertEquals("querySalesStatistics", parameters.path("tools").get(0).path("function").path("name").asString());
        assertTrue(request.getHeaders().keySet().stream().anyMatch("X-DashScope-SSE"::equalsIgnoreCase));
        if ("default".equals(variant)) {
            assertFalse(parameters.has("response_format"));
        } else {
            assertEquals(variant, parameters.path("response_format").path("type").asString());
            if ("json_schema".equals(variant)) assertTrue(parameters.path("response_format").path("json_schema").path("strict").asBoolean());
        }
        // 使用假的传输层，实际 HTTP 和流式回退重试均未发生。
        verify(transport, times(1)).stream(any());
        verify(transport, never()).execute(any());
    }
}
