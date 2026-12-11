package com.bizagent.agent.config;

import io.agentscope.core.message.AssistantMessage;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.message.UserMessage;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.model.transport.HttpRequest;
import io.agentscope.core.model.transport.HttpTransport;
import io.agentscope.extensions.model.openai.OpenAIChatModel;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import reactor.core.publisher.Flux;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 用合成配置离线验证真实模型选择开关与本地额度。 */
class AssistantModelsTest {
    @Test
    void controlledModelUsesCurrentQuestionAfterACompleteHistoricalTurn() {
        var messages = List.<Msg>of(new UserMessage("查 SKU-A 可售库存"),
                new AssistantMessage("SKU-A 可售 20 件。"), new UserMessage("现在查 SKU-B 可售库存"));
        var schema = ToolSchema.builder().name("queryInventory").description("查库存")
                .parameters(Map.of("type", "object", "properties", Map.of())).build();

        var reply = new ControlledBusinessModel().stream(messages, List.of(schema), GenerateOptions.builder().build())
                .blockFirst(Duration.ofSeconds(2));

        assertNotNull(reply);
        var tool = assertInstanceOf(ToolUseBlock.class, reply.getContent().getFirst());
        assertEquals("SKU-B", tool.getInput().get("sku"));
    }

    @Test
    void keyAloneDoesNotEnablePaidCallsOrFallBackToTheControlledModel() {
        var config = new MockEnvironment().withProperty("DASHSCOPE_API_KEY", "synthetic-key")
                .withProperty("DEEPSEEK_API_KEY", "synthetic-key");
        assertEquals("UNAVAILABLE", new AssistantModels(config).state().mode());
        var models = new AssistantModels(config.withProperty("bizagent.ai.mode", "controlled"));
        assertEquals("CONTROLLED", models.state().mode());
        assertEquals("bizagent-controlled", models.model().getModelName());
    }

    @Test
    void dashScopeRequiresRegionModelKeyAndExplicitBudget() {
        var config = new MockEnvironment().withProperty("bizagent.ai.mode", "dashscope")
                .withProperty("bizagent.ai.region", "cn-beijing")
                .withProperty("bizagent.ai.model-id", "qwen-plus")
                .withProperty("bizagent.ai.api-key", "synthetic-config-probe");
        assertEquals("UNAVAILABLE", new AssistantModels(config).state().mode());

        var models = new AssistantModels(config.withProperty("bizagent.ai.provider-request-limit", "2"));
        assertEquals("DASHSCOPE", models.state().mode());
        assertEquals("qwen-plus", models.state().name());
        assertTrue(models.reserveCall());
        assertTrue(models.reserveCall());
        assertFalse(models.reserveCall());
        assertEquals("UNAVAILABLE", models.state().mode());
    }

    @Test
    void qwen4MaxRequiresWorkspaceSpecificPriceAndAnExplicitPositiveRequestLimit() {
        var config = new MockEnvironment().withProperty("bizagent.ai.mode", "dashscope")
                .withProperty("bizagent.ai.model-id", "qwen4-max")
                .withProperty("bizagent.ai.region", "cn-beijing")
                .withProperty("bizagent.ai.api-key", "synthetic-config-probe")
                .withProperty("bizagent.ai.models.qwen.request-limit", "2");
        assertEquals("UNAVAILABLE", new AssistantModels(config).state().mode());

        qwen4MaxPrice(config);
        assertEquals("UNAVAILABLE", new AssistantModels(config).state().mode());
        config.withProperty("bizagent.ai.models.qwen.workspace", "ws-offline-fixture");
        var models = new AssistantModels(config);
        assertEquals("qwen4-max", models.state().name());
        assertEquals(new BigDecimal("10"), models.entry("qwen").spec().price().input());
        assertEquals(new BigDecimal("30"), models.entry("qwen").spec().price().output());
        assertTrue(models.reserveCall());
        assertTrue(models.reserveCall());
        assertFalse(models.reserveCall());
        assertEquals("UNAVAILABLE", new AssistantModels(config.withProperty("bizagent.ai.models.qwen.request-limit", "0")).state().mode());
    }

    @Test
    void qwen4MaxUsesTheNativeMultimodalPathAndKeepsStreamingToolsAndOutputLimit() {
        var config = qwen4MaxPrice(new MockEnvironment().withProperty("bizagent.ai.mode", "dashscope")
                .withProperty("bizagent.ai.models.qwen.id", "qwen4-max")
                .withProperty("bizagent.ai.region", "cn-beijing").withProperty("bizagent.ai.api-key", "offline-fixture")
                .withProperty("bizagent.ai.models.qwen.workspace", "ws-offline-fixture")
                .withProperty("bizagent.ai.models.qwen.request-limit", "1"));
        var entry = new AssistantModels(config).entry("qwen");
        var captured = new AtomicReference<HttpRequest>();
        var transport = mock(HttpTransport.class);
        when(transport.stream(any())).thenAnswer(call -> {
            assertNull(captured.getAndSet(call.getArgument(0)));
            return Flux.empty();
        });
        var model = AssistantModels.dashScope(config, entry.spec(), transport);
        var tool = ToolSchema.builder().name("querySalesStatistics").description("离线经营统计工具")
                .parameters(Map.of("type", "object", "properties", Map.of())).build();
        var messages = List.<Msg>of(new UserMessage("上一轮查哪个店铺？"),
                new AssistantMessage("上一轮为星河旗舰店。"), new UserMessage("请分析支付销量"));
        model.stream(messages, List.of(tool), GenerateOptions.builder().build()).then().block(Duration.ofSeconds(6));
        var wire = captured.get();
        assertNotNull(wire);
        assertEquals("https://ws-offline-fixture.cn-beijing.maas.aliyuncs.com/api/v1/services/aigc/multimodal-generation/generation",
                wire.getUrl());
        assertTrue(wire.getHeaders().keySet().stream().anyMatch("X-DashScope-SSE"::equalsIgnoreCase));
        var body = new JsonMapper().readTree(wire.getBody());
        assertEquals("qwen4-max", body.path("model").asString());
        var wireMessages = body.path("input").path("messages");
        assertEquals(3, wireMessages.size());
        assertTrue(wireMessages.get(0).path("content").isArray());
        assertEquals("assistant", wireMessages.get(1).path("role").asString());
        assertEquals("上一轮为星河旗舰店。", wireMessages.get(1).path("content").get(0).path("text").asString());
        assertEquals("请分析支付销量", wireMessages.get(2).path("content").get(0).path("text").asString());
        var params = body.path("parameters");
        assertEquals("querySalesStatistics", params.path("tools").get(0).path("function").path("name").asString());
        assertTrue(params.path("enable_thinking").isBoolean());
        assertFalse(params.path("enable_thinking").asBoolean());
        assertEquals(1024, params.path("max_tokens").asInt());
        assertTrue(params.path("response_format").isMissingNode());
        verify(transport, times(1)).stream(any());
    }

    /** 使用隔离候选的独立定价配置，不复用 qwen-plus 基线。 */
    private MockEnvironment qwen4MaxPrice(MockEnvironment config) {
        return config.withProperty("bizagent.ai.models.qwen.price.version", "qwen4-max-cn-20261202")
                .withProperty("bizagent.ai.models.qwen.price.input", "10")
                .withProperty("bizagent.ai.models.qwen.price.output", "30");
    }

    @Test
    void deepSeekUsesItsOwnKeyAndStopsAtTheConfiguredRequestLimit() {
        var config = new MockEnvironment().withProperty("bizagent.ai.mode", "deepseek")
                .withProperty("bizagent.ai.model-id", "deepseek-flash")
                .withProperty("DASHSCOPE_API_KEY", "synthetic-dashscope-key")
                .withProperty("bizagent.ai.provider-request-limit", "2");
        assertEquals("UNAVAILABLE", new AssistantModels(config).state().mode());

        var models = new AssistantModels(config.withProperty("DEEPSEEK_API_KEY", "synthetic-deepseek-key"));
        assertInstanceOf(OpenAIChatModel.class, models.model());
        assertEquals("DEEPSEEK", models.state().mode());
        assertEquals("deepseek-flash", models.state().name());
        assertTrue(models.reserveCall());
        assertTrue(models.reserveCall());
        assertFalse(models.reserveCall());
        assertEquals("UNAVAILABLE", models.state().mode());
    }
}
