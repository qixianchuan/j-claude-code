package dev.jclaudecode.llm;

import java.util.Map;

/**
 * Provider 工厂(ADR-002):按配置选择适配器。
 * 读取顺序:CLI 参数(--provider/--model)> 环境变量(JCC_PROVIDER 及各家的 *_API_KEY)> 默认 Anthropic。
 * 密钥只从环境变量读取,绝不明文入库/入参(FR-42/NFR-3)。
 */
public final class Providers {

    /** 未设置 JCC_PROVIDER 时使用的供应商(对齐 ADR-002 的主选:Anthropic)。 */
    public static final String DEFAULT_PROVIDER = "anthropic";

    private Providers() {
    }

    /**
     * 按环境变量选择供应商(等价于 {@code fromEnv(null)})。
     *
     * @return 已就绪的 Provider 实例
     * @throws IllegalStateException 选中的供应商缺少必需的环境变量(如 API key),
     *                               或 JCC_PROVIDER 是不支持的值
     */
    public static ChatProvider fromEnv() {
        return fromEnv(null);
    }

    /**
     * 按配置选择适配器并创建;modelOverride 非空时覆盖各家 *_MODEL 环境变量(--model 旗标,notes/14 D1)。
     * 优先级:CLI 旗标 > 环境变量(JCC_PROVIDER + 各家 *_API_KEY / *_MODEL)> 各家默认。
     * 密钥只从环境变量读取,绝不明文入库/入参(FR-42/NFR-3)。
     *
     * @param modelOverride CLI {@code --model} 指定的模型名;null 或空白表示不覆盖(用各家 *_MODEL)
     * @return 已就绪的 Provider 实例
     * @throws IllegalStateException 选中的供应商缺少必需的环境变量(如 API key),
     *                               或 JCC_PROVIDER 是不支持的值
     */
    public static ChatProvider fromEnv(String modelOverride) {
        String which = System.getenv("JCC_PROVIDER");
        if (which == null || which.isBlank()) {
            which = DEFAULT_PROVIDER;
        }
        String provider = which.trim().toLowerCase();
        // 启动时预检:验证 provider 对应的 API key 是否存在(notes/40 D1/D2/D3)
        validateKeyExists(provider);
        return switch (provider) {
            case "anthropic", "claude" -> AnthropicProvider.fromEnv(modelOverride);
            case "openai", "openai-compatible" -> OpenAICompatProvider.fromEnv(modelOverride);
            default -> throw new IllegalStateException("未知 provider: " + provider + "(支持: anthropic | openai)");
        };
    }

    /**
     * 预检 API key(notes/40 D1~D3):在创建 Provider 前验证对应 key 已设置,
     * 不匹配时抛带上下文的 IllegalStateException,帮助用户快速定位问题。
     */
    private static void validateKeyExists(String provider) {
        String requiredKey = switch (provider) {
            case "anthropic", "claude" -> "ANTHROPIC_API_KEY";
            case "openai", "openai-compatible" -> "OPENAI_API_KEY";
            default -> null; // 未知 provider 在 switch 里已处理
        };
        if (requiredKey == null) return;
        String value = System.getenv(requiredKey);
        validateKey(provider, requiredKey, value);
    }

    /**
     * 核心校验逻辑(包私有,便于测试):provider 名 + 所需 key 名 + key 当前值。
     * 不存在时收集已有 *_API_KEY 辅助排查(notes/40 D3)。
     */
    static void validateKey(String provider, String requiredKey, String value) {
        if (value != null && !value.isBlank()) return;
        StringBuilder found = new StringBuilder();
        for (Map.Entry<String, String> e : System.getenv().entrySet()) {
            if (e.getKey().endsWith("_API_KEY") && e.getValue() != null && !e.getValue().isBlank()) {
                found.append(e.getKey()).append(", ");
            }
        }
        String hint = found.length() > 0
                ? "(检测到 " + found.substring(0, found.length() - 2) + ")"
                : "(未检测到任何 *_API_KEY)";
        throw new IllegalStateException(
                "JCC_PROVIDER=" + provider + " 需要 " + requiredKey + " 但未设置 " + hint);
    }
}
