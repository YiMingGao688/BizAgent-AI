package com.bizagent.agent.config;

import io.agentscope.extensions.model.openai.OpenAIChatModel;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.*;

/** 用合成配置离线验证真实模型选择开关与本地额度。 */
class AssistantModelsTest {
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
