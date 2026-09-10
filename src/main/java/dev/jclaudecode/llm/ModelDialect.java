package dev.jclaudecode.llm;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * OpenAI 兼容方言适配(notes/336,学自 soloncode-ref 的 {@code config/models/ModelsAdapterManager}
 * 与其 {@code ReasoningSupportUtil};此处只取"新模型不兼容旧参数"这一条最小必要能力)。
 *
 * <p><b>要解决的问题</b>:OpenAI 的推理系模型(o1/o3/o4、gpt-5 及以后)**不接受**
 * {@code max_tokens},必须改用 {@code max_completion_tokens},否则请求直接 400 —
 * 表现是"换了个新模型就用不了",而报文只回一句参数错误,不容易联想到是参数名的事。</p>
 *
 * <p><b>判定口径</b>:取模型名最后一段(去掉 {@code vendor/} 前缀)做前缀匹配,
 * 命中 {@code o1/o2/…/o9} 或 {@code gpt-5} 家族即认为需要新字段。
 * 刻意保守 —— 只覆盖确定的家族,不吃 {@code gpt-4o} 这类仍走 {@code max_tokens} 的模型。</p>
 *
 * <p><b>逃生口</b>:{@code JCC_OPENAI_TOKEN_FIELD=max_tokens|max_completion_tokens} 可强制指定,
 * 供自建网关/未来新模型命名变化时使用,不必等本表更新。</p>
 */
public final class ModelDialect {

    /** 可选的推理强度(仅当模型支持且用户显式配置时才发送)。 */
    public static final Set<String> EFFORT_LEVELS = Set.of("minimal", "low", "medium", "high");

    private ModelDialect() {
    }

    /** 该模型是否必须用 {@code max_completion_tokens} 而不是 {@code max_tokens}。 */
    public static boolean usesMaxCompletionTokens(String model) {
        return usesMaxCompletionTokens(model, System.getenv());
    }

    static boolean usesMaxCompletionTokens(String model, Map<String, String> env) {
        String forced = env.get("JCC_OPENAI_TOKEN_FIELD");
        if (forced != null) {
            String f = forced.strip();
            // 只认两个合法取值;写错(或拼错)时回落到按模型判定,不因配错而把请求搞成 400
            if ("max_completion_tokens".equals(f)) {
                return true;
            }
            if ("max_tokens".equals(f)) {
                return false;
            }
        }
        String family = family(model);
        return family.startsWith("gpt-5") || isReasoningSeries(family);
    }

    /** 模型是否支持 {@code reasoning_effort} 参数(o 系列与 gpt-5 家族)。 */
    public static boolean supportsReasoningEffort(String model) {
        String family = family(model);
        return family.startsWith("gpt-5") || isReasoningSeries(family);
    }

    /**
     * 用户配置的推理强度;未配置或取值非法时返回 null(不发送该参数)。
     */
    public static String reasoningEffort() {
        String raw = System.getenv("JCC_REASONING_EFFORT");
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String v = raw.strip().toLowerCase(Locale.ROOT);
        return EFFORT_LEVELS.contains(v) ? v : null;
    }

    /**
     * 按方言写入输出上限(必要时附带 {@code reasoning_effort})。
     *
     * @param body      请求体(就地修改)
     * @param model     模型名
     * @param maxTokens 期望的输出上限
     * @return 实际写入的字段名,便于调用方/测试断言
     */
    public static String applyTokenLimit(ObjectNode body, String model, int maxTokens) {
        String field = usesMaxCompletionTokens(model) ? "max_completion_tokens" : "max_tokens";
        body.put(field, maxTokens);
        if (supportsReasoningEffort(model)) {
            String effort = reasoningEffort();
            if (effort != null) {
                body.put("reasoning_effort", effort);
            }
        }
        return field;
    }

    /** 模型名最后一段(去掉 {@code vendor/} 前缀)小写化;null 安全。 */
    static String family(String model) {
        if (model == null || model.isBlank()) {
            return "";
        }
        String m = model.strip().toLowerCase(Locale.ROOT);
        int slash = m.lastIndexOf('/');
        return slash >= 0 ? m.substring(slash + 1) : m;
    }

    private static boolean isReasoningSeries(String family) {
        if (family.length() < 2 || family.charAt(0) != 'o') {
            return false;
        }
        // o1 / o3 / o4-mini ...(排除 "opus" 这类非数字后缀)
        return Character.isDigit(family.charAt(1));
    }

    /** 便于测试与错误提示:列出本表当前识别的家族。 */
    static List<String> knownFamilies() {
        return List.of("o1", "o3", "o4", "gpt-5");
    }
}
