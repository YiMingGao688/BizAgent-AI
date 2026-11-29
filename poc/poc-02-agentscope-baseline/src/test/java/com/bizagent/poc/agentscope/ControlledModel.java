package com.bizagent.poc.agentscope;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;

import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.util.JsonUtils;
import reactor.core.publisher.Flux;

/** 捕获真实 Harness 送入 Model 的参数，使用完全可控的响应。 */
final class ControlledModel implements Model {

    final AtomicInteger requests = new AtomicInteger();
    final List<List<ToolSchema>> requestSchemas = new CopyOnWriteArrayList<>();
    final List<String> modelInputs = new CopyOnWriteArrayList<>();
    final List<String> toolResults = new CopyOnWriteArrayList<>();

    private final BiFunction<Integer, List<Msg>, Flux<ChatResponse>> behavior;

    ControlledModel(BiFunction<Integer, List<Msg>, Flux<ChatResponse>> behavior) {
        this.behavior = behavior;
    }

    @Override
    public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> schemas, GenerateOptions options) {
        requestSchemas.add(List.copyOf(schemas));
        modelInputs.add(String.join("\n", messages.stream().map(Msg::getTextContent).toList()));
        toolResults.addAll(resultTexts(messages));
        return behavior.apply(requests.incrementAndGet(), messages);
    }

    @Override
    public String getModelName() { return "controlled-poc-model"; }

    static Map<String, Object> inventoryArgs() {
        return Map.of("sku", "SKU-01", "shopId", "shop-01");
    }

    static Map<String, Object> salesArgs() {
        return Map.of("shopId", "shop-01", "date", "2026-11-20", "status", "PAID",
                "minimumGross", new BigDecimal("10.01"));
    }

    static ToolUseBlock tool(String id, String name, Map<String, Object> args) {
        return ToolUseBlock.builder().id(id).name(name).input(args)
                .content(JsonUtils.getJsonCodec().toJson(args)).build();
    }

    static ChatResponse requestTools(ToolUseBlock... calls) {
        return ChatResponse.builder().content(List.of(calls)).finishReason("tool_calls").build();
    }

    static ChatResponse answer(String json) {
        return ChatResponse.builder()
                .content(List.of(TextBlock.builder().text(json).build())).finishReason("stop").build();
    }

    static List<String> refs(List<Msg> messages) {
        return resultTexts(messages).stream().filter(text -> text.startsWith("{")).map(text ->
                JsonUtils.getJsonCodec().fromJson(text, Map.class).get("ref"))
                .filter(String.class::isInstance).map(String.class::cast).distinct().toList();
    }

    static String selection(List<Msg> messages) {
        return JsonUtils.getJsonCodec().toJson(Map.of("evidence", refs(messages)));
    }

    private static List<String> resultTexts(List<Msg> messages) {
        return messages.stream().flatMap(message -> message.getContentBlocks(ToolResultBlock.class).stream())
                .flatMap(block -> block.getOutput().stream())
                .filter(TextBlock.class::isInstance).map(TextBlock.class::cast).map(TextBlock::getText).toList();
    }
}
