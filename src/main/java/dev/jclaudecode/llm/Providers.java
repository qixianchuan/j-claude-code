package dev.jclaudecode.llm;

/**
 * Provider 工厂(ADR-002):按配置选择适配器。
 * 读取顺序:CLI 参数(--provider/--model)> 环境变量(JCC_PROVIDER 及各家的 *_API_KEY)> 默认 Anthropic。
 * 密钥只从环境变量读取,绝不明文入库/入参(FR-42/NFR-3)。
 */
public final class Providers {

    public static final String DEFAULT_PROVIDER = "anthropic";

    private Providers() {
    }

    public static ChatProvider fromEnv() {
        return fromEnv(null);
    }

    /**
     * 按配置选择适配器并创建;modelOverride 非空时覆盖各家 *_MODEL 环境变量(--model 旗标,notes/14 D1)。
     * 优先级:CLI 旗标 > 环境变量(JCC_PROVIDER + 各家 *_API_KEY / *_MODEL)> 各家默认。
     * 密钥只从环境变量读取,绝不明文入库/入参(FR-42/NFR-3)。
     */
    public static ChatProvider fromEnv(String modelOverride) {
        String which = System.getenv("JCC_PROVIDER");
        if (which == null || which.isBlank()) {
            which = DEFAULT_PROVIDER;
        }
        return switch (which.trim().toLowerCase()) {
            case "anthropic", "claude" -> AnthropicProvider.fromEnv(modelOverride);
            case "openai", "openai-compatible" -> OpenAICompatProvider.fromEnv(modelOverride);
            default -> throw new IllegalStateException("未知 provider: " + which + "(支持: anthropic | openai)");
        };
    }
}
