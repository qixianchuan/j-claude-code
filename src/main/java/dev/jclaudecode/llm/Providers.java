package dev.jclaudecode.llm;

import java.util.Locale;
import java.util.Map;

/**
 * Provider 工厂(ADR-002):按配置选择适配器。
 * 读取顺序:CLI 参数(--model)> 环境变量(JCC_PROVIDER / JCC_MODEL 及各家的 *_API_KEY / *_MODEL)> 默认 Anthropic。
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
     * 优先级:CLI 旗标 > {@code JCC_MODEL}(中立默认,notes/379)> 各家 {@code *_MODEL} > 各家内置默认。
     * 密钥只从环境变量读取,绝不明文入库/入参(FR-42/NFR-3)。
     *
     * @param modelOverride CLI {@code --model} 指定的模型名;null 或空白表示不覆盖
     * @return 已就绪的 Provider 实例
     * @throws IllegalStateException 选中的供应商缺少必需的环境变量(如 API key),
     *                               或 JCC_PROVIDER 是不支持的值
     */
    public static ChatProvider fromEnv(String modelOverride) {
        Selection selection = resolve(System.getenv(), modelOverride);
        return switch (selection.provider()) {
            case "anthropic", "claude" -> AnthropicProvider.fromEnv(selection.model());
            case "openai", "openai-compatible" -> OpenAICompatProvider.fromEnv(selection.model());
            default -> throw unknownProvider(selection.provider());
        };
    }

    /** 环境解析结果：规范化 provider 名 + 生效模型名（null 表示交给各家 *_MODEL/默认）。 */
    record Selection(String provider, String model) {
    }

    /**
     * 从注入的环境表解析 provider 选择与模型优先级（包内可测，生产传 {@code System.getenv()}）。
     *
     * <p>顺序与原 fromEnv 完全一致：JCC_PROVIDER 缺省/空白回落 anthropic → trim+lower →
     * 未知 provider 报错 → 预检对应 *_API_KEY → 解析 CLI/JCC_MODEL 优先级。
     *
     * @param env           环境变量表
     * @param modelOverride CLI --model 覆盖值；null/空白不覆盖
     * @return 规范化后的选择结果
     */
    static Selection resolve(Map<String, String> env, String modelOverride) {
        String which = env.get("JCC_PROVIDER");
        if (which == null || which.isBlank()) {
            which = DEFAULT_PROVIDER;
        }
        String provider = which.trim().toLowerCase(Locale.ROOT);
        String requiredKey = requiredKeyFor(provider);
        if (requiredKey == null) {
            throw unknownProvider(provider);
        }
        validateKey(provider, requiredKey, env.get(requiredKey), env);
        String effectiveModel = resolveModel(modelOverride, env.get("JCC_MODEL"));
        return new Selection(provider, effectiveModel);
    }

    private static String requiredKeyFor(String provider) {
        return switch (provider) {
            case "anthropic", "claude" -> "ANTHROPIC_API_KEY";
            case "openai", "openai-compatible" -> "OPENAI_API_KEY";
            default -> null;
        };
    }

    private static IllegalStateException unknownProvider(String provider) {
        return new IllegalStateException("未知 provider: " + provider + "(支持: anthropic | openai)");
    }

    /**
     * 反推当前模型名的<b>来源</b>(notes/381,供 {@code /doctor} 展示):把"生效值"
     * 与两个环境变量比对,相等即说明来自那里;都不等则只可能是 {@code --model} 或内置默认。
     *
     * <p>刻意用"反推"而不是"记下 CLI 覆盖":诊断功能不值得为它引入一份可变全局状态,
     * 而 {@code info.model()} 本来就是唯一权威的生效值。
     *
     * @param effectiveModel 生效模型名(通常取 {@code provider.info().model()})
     * @param jccModel       {@code JCC_MODEL}
     * @param providerModel  各家 {@code *_MODEL}
     * @return 人类可读的来源说明
     */
    public static String sourceOf(String effectiveModel, String jccModel, String providerModel) {
        if (effectiveModel == null || effectiveModel.isBlank()) {
            return "未知";
        }
        String m = effectiveModel.strip();
        if (jccModel != null && !jccModel.isBlank() && jccModel.strip().equals(m)) {
            return "环境变量 JCC_MODEL";
        }
        if (providerModel != null && !providerModel.isBlank() && providerModel.strip().equals(m)) {
            return "环境变量 *_MODEL";
        }
        return "--model 或内置默认";
    }

    /**
     * 模型名解析(notes/379,G64):{@code --model} 旗标优先,其次 {@code JCC_MODEL},
     * 两者都没有则返回 null(交给各家读自己的 {@code *_MODEL} 与内置默认)。
     *
     * <p>{@code JCC_MODEL} 此前只写在 {@code --help} 里、源码从不读取——"文档承诺但没实现"
     * 属硬伤,本轮落实为真正的中立默认模型名。空串按未设置处理(与其它 JCC_* 口径一致)。
     */
    static String resolveModel(String cliModel, String jccModel) {
        if (cliModel != null && !cliModel.isBlank()) {
            return cliModel.strip();
        }
        return jccModel != null && !jccModel.isBlank() ? jccModel.strip() : null;
    }

    /**
     * 核心校验逻辑(包私有,便于测试):provider 名 + 所需 key 名 + key 当前值。
     * 不存在时收集已有 *_API_KEY 辅助排查(notes/40 D3)。
     *
     * @param provider    规范化 provider 名
     * @param requiredKey 所需 key 名
     * @param value       当前值
     * @param env         环境变量表(生产为 System.getenv())
     */
    static void validateKey(String provider, String requiredKey, String value, Map<String, String> env) {
        if (value != null && !value.isBlank()) return;
        StringBuilder found = new StringBuilder();
        for (Map.Entry<String, String> e : env.entrySet()) {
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

    /**
     * 兼容旧测试入口：以当前进程环境变量作为辅助排查来源。
     *
     * @param provider    规范化 provider 名
     * @param requiredKey 所需 key 名
     * @param value       当前值
     */
    static void validateKey(String provider, String requiredKey, String value) {
        validateKey(provider, requiredKey, value, System.getenv());
    }
}
