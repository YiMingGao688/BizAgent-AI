package com.bizagent.agent.config;

import com.bizagent.agent.dto.AgentAnswer.ModelState;
import com.bizagent.agent.governance.ModelRate;
import com.bizagent.agent.harness.ToolProtocolTrace;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.ExecutionConfig;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.transport.HttpTransport;
import io.agentscope.core.model.transport.HttpTransportConfig;
import io.agentscope.core.model.transport.JdkHttpTransport;
import io.agentscope.extensions.model.dashscope.DashScopeChatModel;
import io.agentscope.extensions.model.dashscope.EndpointType;
import io.agentscope.extensions.model.openai.OpenAIChatModel;
import io.agentscope.extensions.model.openai.compat.deepseek.DeepSeekFormatter;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.net.http.HttpClient;
import java.time.Duration;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** 服务端模型目录。客户端只使用目录键，凭据只用于构造供应商客户端。 */
@Component
@Profile("local & !demo & !prod & !production")
public final class AssistantModels {
    public static final String FIXTURE = "controlled";
    private static final String QWEN4_MAX = "qwen4-max";
    private final Map<String, Entry> catalog;
    private final String preferred;
    private final boolean simulated;

    AssistantModels(Environment config) {
        String requested = config.getProperty("bizagent.ai.mode", "deepseek");
        preferred = "dashscope".equals(requested) ? "qwen" : requested;
        simulated = FIXTURE.equals(preferred);
        var entries = new LinkedHashMap<String, Entry>();
        entries.put("deepseek", remote(config, "deepseek", "deepseek-flash", "DEEPSEEK", 32_768,
                "https://api.deepseek.com", ModelRate.deepSeek()));
        String qwenOrigin = qwenOrigin(config);
        boolean international = "ap-southeast-1".equals(config.getProperty("bizagent.ai.region"));
        entries.put("qwen", remote(config, "qwen", "qwen-plus", "DASHSCOPE", 32_768, qwenOrigin, ModelRate.qwen(international)));
        entries.put(FIXTURE, fixture(config, FIXTURE, false, simulated));
        if (simulated && config.getProperty("bizagent.ai.fixtures.large", Boolean.class, false)) {
            entries.put("controlled-large", fixture(config, "controlled-large", true, true));
        }
        catalog = Map.copyOf(entries);
    }

    /** 目录状态按真实或可控运行模式分区。实时调用额度在客户端边界再次扣减。 */
    private Entry remote(Environment env, String key, String naturalId, String provider, int context, String origin, ModelRate baseline) {
        String prefix = "bizagent.ai.models." + key;
        boolean isDefault = key.equals(preferred);
        int legacy = isDefault ? env.getProperty("bizagent.ai.provider-request-limit", Integer.class, 0) : 0;
        int cap = Math.max(0, env.getProperty(prefix + ".request-limit", Integer.class, legacy));
        String id = env.getProperty(prefix + ".id", env.getProperty("bizagent.ai.model-id", isDefault ? "" : naturalId));
        if (!isDefault && env.getProperty(prefix + ".id") == null) id = naturalId;
        if (id.isBlank()) id = naturalId;
        boolean validId = validModelId(key, id);
        if (!validId) id = naturalId;
        boolean customPrice = env.containsProperty(prefix + ".price.version") && env.containsProperty(prefix + ".price.input")
                && env.containsProperty(prefix + ".price.output");
        int maximum = customPrice || "deepseek".equals(key) ? 1_000_000 : 128_000;
        var bound = Math.clamp(env.getProperty(prefix + ".context-tokens", Integer.class, context), 2048, maximum);
        int seconds = Math.clamp(env.getProperty(prefix + ".timeout-seconds", Integer.class, 40), 1, 40);
        String endpoint = validOrigin(env.getProperty(prefix + ".endpoint", origin), origin);
        boolean known = id.equals(naturalId);
        // 新模型使用地域工作空间端点及专有计价，缺失时保持不可用。
        boolean workspaceReady = !QWEN4_MAX.equals(id) || !env.getProperty(prefix + ".workspace", "").isBlank();
        boolean enabled = validId && (known || customPrice) && workspaceReady && !simulated
                && env.getProperty(prefix + ".enabled", Boolean.class, cap > 0);
        var capabilities = new Capability(env.getProperty(prefix + ".tools", Boolean.class, true),
                env.getProperty(prefix + ".structured", Boolean.class, true),
                env.getProperty(prefix + ".streaming", Boolean.class, "qwen".equals(key)));
        ModelRate price;
        try {
            price = ModelRate.load(env, prefix + ".price", baseline);
        } catch (RuntimeException invalid) {
            // 模型不可用不能阻断经营工作台或回退到可控模型。
            price = baseline;
            enabled = false;
        }
        var spec = new Spec(key, provider, id, endpoint, capabilities, bound, seconds, enabled,
                env.getProperty(prefix + ".priority", Integer.class, "qwen".equals(key) ? 20 : 10),
                fallbackKey(env, prefix), env.getProperty(prefix + ".route-approved", Boolean.class, "deepseek".equals(key) && known),
                env.getProperty(prefix + ".capacity", Integer.class, "qwen".equals(key) ? 2 : 1), price, false);
        Model model = enabled && cap > 0 && endpoint != null ? ("qwen".equals(key)
                ? dashScope(env, spec, providerTransport()) : deepSeek(env, id, endpoint, seconds, capabilities.streaming())) : null;
        return new Entry(spec, model, new AtomicInteger(cap));
    }

    /** 百炼 Qwen4-Max 的稳定 ID 使用不同前缀，仅将已确认的完整 ID 加入候选。 */
    private static boolean validModelId(String key, String id) {
        return id.matches(key + "-[a-zA-Z0-9._-]{1,70}") || "qwen".equals(key) && QWEN4_MAX.equals(id);
    }

    private static String fallbackKey(Environment env, String prefix) {
        String value = env.getProperty(prefix + ".fallback", "");
        return value.matches("[a-z0-9-]{1,40}") && !value.startsWith("sk-") ? value : "";
    }

    /** 固定原生域名，部署配置可选官方端点，禁止任意 URL、路径、端口和重定向。 */
    private static String validOrigin(String requested, String official) {
        if (requested == null || official == null) return null;
        String normalized = requested.replaceFirst("/$", "");
        return normalized.equals(official) ? URI.create(normalized).toString() : null;
    }

    private static String qwenOrigin(Environment config) {
        String region = config.getProperty("bizagent.ai.region", "");
        String workspace = config.getProperty("bizagent.ai.models.qwen.workspace", "");
        if (!workspace.isBlank()) {
            return List.of("cn-beijing", "ap-southeast-1").contains(region) && workspace.matches("[a-z0-9][a-z0-9-]{2,63}")
                    ? "https://" + workspace + "." + region + ".maas.aliyuncs.com" : null;
        }
        return switch (region) {
            case "cn-beijing" -> "https://dashscope.aliyuncs.com";
            case "ap-southeast-1" -> "https://dashscope-intl.aliyuncs.com";
            default -> null;
        };
    }

    /** 百炼密钥仅用于所配置地域的官方原生接口。Qwen4-Max 采用 SDK 的多模态端点格式。 */
    static Model dashScope(Environment config, Spec spec, HttpTransport transport) {
        String apiKey = config.getProperty("bizagent.ai.api-key", config.getProperty("DASHSCOPE_API_KEY", ""));
        if (!validModelId("qwen", spec.modelId()) || apiKey.isBlank()) return null;
        return DashScopeChatModel.builder()
                .apiKey(apiKey).modelName(spec.modelId()).baseUrl(spec.endpoint())
                .httpTransport(ToolProtocolTrace.observeDashScope(transport))
                .endpointType(QWEN4_MAX.equals(spec.modelId()) ? EndpointType.MULTIMODAL : EndpointType.AUTO)
                .enableSearch(false).enableThinking(false).enableEncrypt(false).stream(spec.capability().streaming())
                .defaultOptions(providerOptions(spec.timeoutSeconds()).build())
                .build();
    }

    /** DeepSeek 官方接口使用 SDK 的兼容格式化器。业务结果仍由应用解码和核验。 */
    private static Model deepSeek(Environment config, String modelId, String origin, int timeout, boolean streaming) {
        String apiKey = config.getProperty("DEEPSEEK_API_KEY", "");
        if (!modelId.matches("deepseek-[a-zA-Z0-9._-]{1,70}") || apiKey.isBlank()) {
            return null;
        }
        return OpenAIChatModel.builder()
                .apiKey(apiKey).modelName(modelId).baseUrl(origin)
                .endpointPath("/chat/completions").formatter(new DeepSeekFormatter())
                .httpTransport(providerTransport()).stream(streaming)
                .generateOptions(providerOptions(timeout)
                        .additionalBodyParams(Map.of("thinking", Map.of("type", "disabled"),
                                "response_format", Map.of("type", "json_object"))).build())
                .build();
    }

    /** 独立重写预算仍使用同一官方端点、兼容适配器和禁重试的模型配置。 */
    static Model knowledgeRewriteModel(Environment config) { return deepSeek(config, "deepseek-flash", "https://api.deepseek.com", 7, false); }

    /** 禁止重定向，避免供应商凭据离开配置的服务端点。 */
    private static JdkHttpTransport providerTransport() {
        var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8))
                .followRedirects(HttpClient.Redirect.NEVER).build();
        return new JdkHttpTransport(client, HttpTransportConfig.defaults());
    }

    /** 限制单次请求及模型输出，避免 SDK 重试额外消耗额度。 */
    private static GenerateOptions.Builder providerOptions(int timeout) {
        return GenerateOptions.builder().maxTokens(1024)
                .executionConfig(ExecutionConfig.builder().maxAttempts(1)
                        .timeout(Duration.ofSeconds(timeout)).build());
    }

    /** 返回实际模型状态。缺少配置或额度耗尽时显示不可用。 */
    public ModelState state() {
        var entry = entry(preferred);
        return entry == null ? new ModelState("UNAVAILABLE", null) : entry.state();
    }

    /** @return 初始配置的模型，可为空，使用前由调用边界验证额度 */
    public Model model() {
        var entry = entry(preferred);
        return entry == null ? null : entry.model();
    }

    /** @return 是否成功领取一次实际供应商请求额度 */
    public boolean reserveCall() {
        var entry = entry(preferred);
        return entry != null && entry.reserve();
    }

    /** @return 部署选择的默认目录键 */
    public String preferred() { return preferred; }

    /** @param key 服务端目录键
     * @return 元数据及服务端客户端，未知时为空
     */
    public Entry entry(String key) { return key == null ? null : catalog.get(key); }

    /** @return 当前目录的固定快照，按优先级和键排列 */
    public List<Entry> entries() {
        return catalog.values().stream().sorted(java.util.Comparator.comparingInt((Entry slot) -> slot.spec().priority())
                .thenComparing(slot -> slot.spec().key())).toList();
    }

    private static Entry fixture(Environment env, String key, boolean large, boolean enabled) {
        String prefix = "bizagent.ai.models." + key;
        var spec = new Spec(key, "CONTROLLED", large ? "bizagent-controlled-large" : "bizagent-controlled", null,
                new Capability(true, true, false), large ? 65_536 : 32_768, 4, enabled, large ? 50 : 10,
                fallbackKey(env, prefix), true, large ? 2 : 1, ModelRate.fixture(large), true);
        return new Entry(spec, enabled ? new FixtureModel(spec.modelId(), large) : null, null);
    }

    /** 只显示模型实际配置能力。声明的能力还需经过现有工具及结果验证。 */
    public record Capability(boolean tools, boolean structured, boolean streaming) {}

    /** @param key 稳定的目录键
     *  @param provider 官方适配器的供应方代码
     *  @param modelId 供应方发布的模型 ID 或本地测试模型名称
     *  @param endpoint 已验证的服务端点
     *  @param capability 部署声明的模型能力
     *  @param contextTokens 单次调用可接受的应用上下文上限
     *  @param timeoutSeconds 单个模型请求时限
     *  @param enabled 部署启用状态
     *  @param priority 优先级，数值较小的优先
     *  @param fallback 运维显式配置的备选目录键
     *  @param routeApproved 已获批准参与自动路由和降级
     *  @param capacity 结构信号对应的应用容量档位
     *  @param price 当前计价快照
     *  @param simulated 本机测试标记
     */
    public record Spec(String key, String provider, String modelId, String endpoint, Capability capability,
                       int contextTokens, int timeoutSeconds, boolean enabled, int priority, String fallback,
                       boolean routeApproved, int capacity, ModelRate price, boolean simulated) {}

    /** SDK 客户端和限次计数的内部组合，接口禁止序列化本类型。 */
    public record Entry(Spec spec, Model model, AtomicInteger remaining) {
        public boolean ready() { return model != null && (remaining == null || remaining.get() > 0); }
        public boolean reserve() { return model != null && (remaining == null || remaining.getAndUpdate(n -> Math.max(0, n - 1)) > 0); }
        public ModelState state() {
            return ready() ? new ModelState(spec.provider(), spec.modelId()) : new ModelState("UNAVAILABLE", null);
        }
    }

    /** 仅可控目录生成明确标记的合成用量，场景问答仍复用现有测试模型。 */
    private record FixtureModel(String getModelName, boolean large) implements Model {
        @Override
        public reactor.core.publisher.Flux<ChatResponse> stream(List<io.agentscope.core.message.Msg> messages,
                List<io.agentscope.core.model.ToolSchema> schemas, GenerateOptions options) {
            int input = messages.stream().mapToInt(msg -> msg.getTextContent() == null ? 0 : msg.getTextContent().length()).sum();
            var usage = ChatUsage.builder().inputTokens(input + (large ? 240 : 80)).outputTokens(large ? 110 : 60)
                    .cachedTokens(Math.min(32, input)).build();
            return new ControlledBusinessModel().stream(messages, schemas, options)
                    .map(answer -> ChatResponse.builder().id(answer.getId()).content(answer.getContent())
                            .finishReason(answer.getFinishReason()).usage(usage).build());
        }
    }
}
