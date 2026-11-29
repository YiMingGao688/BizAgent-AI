package com.bizagent.agent.governance;

import com.bizagent.common.telemetry.AiTelemetry.Kind;
import org.springframework.core.env.Environment;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** 百万 Token 单价快照。不同币种分别计量，未知缓存按普通输入估算。 */
public record ModelRate(String version, String currency, BigDecimal input, BigDecimal output, BigDecimal cachedInput) {
    public ModelRate {
        if (version == null || !version.matches("[a-zA-Z0-9_.-]{1,48}") || version.startsWith("sk-")
                || !("CNY".equals(currency) || "USD".equals(currency))
                || !valid(input) || !valid(output) || !valid(cachedInput) || cachedInput.compareTo(input) > 0) {
            throw new IllegalArgumentException("Invalid price configuration");
        }
    }

    /** 输入缓存命中是输入的子集，不能重复计价。 */
    public BigDecimal estimate(long in, long out, long cached) {
        return input.multiply(BigDecimal.valueOf(in - cached)).add(cachedInput.multiply(BigDecimal.valueOf(cached)))
                .add(output.multiply(BigDecimal.valueOf(out))).movePointLeft(6).setScale(10, RoundingMode.CEILING);
    }

    /** 通过部署配置覆盖固定基线。应按模型当前 ID、地域和计价版本共同修改。 */
    public static ModelRate load(Environment env, String prefix, ModelRate baseline) {
        boolean changed = env.containsProperty(prefix + ".input") || env.containsProperty(prefix + ".output")
                || env.containsProperty(prefix + ".cached-input") || env.containsProperty(prefix + ".currency");
        String version = env.getProperty(prefix + ".version", baseline.version);
        if (changed && baseline.version.equals(version)) throw new IllegalArgumentException("Pricing override requires a new version");
        BigDecimal input = env.getProperty(prefix + ".input", BigDecimal.class, baseline.input);
        return new ModelRate(version,
                env.getProperty(prefix + ".currency", baseline.currency), input,
                env.getProperty(prefix + ".output", BigDecimal.class, baseline.output),
                env.getProperty(prefix + ".cached-input", BigDecimal.class, input.equals(baseline.input) ? baseline.cachedInput : input));
    }

    public static ModelRate deepSeek() { return rate("deepseek-peak-20261129", "USD", "0.30", "1.20", "0.006"); }

    public static ModelRate qwen(boolean international) {
        return international ? rate("qwen-plus-sg-20261129", "CNY", "2.936", "8.807", "2.936")
                : rate("qwen-plus-cn-20261129", "CNY", "0.80", "2.00", "0.80");
    }

    public static ModelRate fixture(boolean large) {
        return large ? rate("fixture-v1", "CNY", "4", "12", "1") : rate("fixture-v1", "CNY", "1", "3", "0.25");
    }

    /** 向量、重排和重写各自保留独立的计价来源与类别。 */
    static ModelRate knowledge(Environment env, Kind kind) {
        if (kind == Kind.REWRITE) return load(env, "bizagent.governance.prices.rewrite", deepSeek());
        String region = env.getProperty("bizagent.knowledge.embedding.region", "cn-beijing");
        String input = "0.50";
        if ("ap-southeast-1".equals(region)) input = kind == Kind.EMBEDDING ? "0.514" : "0.74942";
        if ("cn-hongkong".equals(region)) input = "0.51";
        String key = kind.name().toLowerCase(java.util.Locale.ROOT);
        return load(env, "bizagent.governance.prices." + key, rate(key + "-" + region + "-20261129", "CNY", input, "0", input));
    }

    private static ModelRate rate(String version, String currency, String input, String output, String cache) {
        return new ModelRate(version, currency, new BigDecimal(input), new BigDecimal(output), new BigDecimal(cache));
    }

    private static boolean valid(BigDecimal amount) { return amount != null && amount.signum() >= 0 && amount.compareTo(BigDecimal.valueOf(10000)) <= 0; }
}
