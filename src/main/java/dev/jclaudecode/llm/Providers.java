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
        String which = System.getenv("JCC_PROVIDER");
        if (which == null || which.isBlank()) {
            which = DEFAULT_PROVIDER;
        }
        return switch (which.trim().toLowerCase()) {
            case "anthropic", "claude" -> AnthropicProvider.fromEnv();
            case "openai", "openai-compatible" -> throw new UnsupportedOperationException(
                    "OpenAI 兼容适配器是 FR-40 的计划内切片,尚未实现(排队中)。当前请用 JCC_PROVIDER=anthropic。");
            default -> throw new IllegalStateException("未知 provider: " + which + "(支持: anthropic)");
        };
    }
}
