package dev.jclaudecode.llm;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@link Providers#sourceOf} 的来源反推(补覆盖率,审查批次 15 建议项)。
 *
 * <p>该方法是 {@code /doctor}「provider 检查」的唯一依据(Cli:1778):当模型名不对时,
 * 用户靠它判断"这个模型名到底哪来的"。判错就直接把人往错误方向带 —— 例如实际来自
 * {@code --model} 却报成"环境变量 JCC_MODEL",用户会去检查一个根本没生效的变量。
 *
 * <p>另注:先前用 {@code grep sourceOf} 判断"是否已覆盖"是**错的** ——
 * {@code StatusCommandTest} 里有个叫 {@code statusLinesSharedSingleSourceOfTruth} 的
 * 用例名,字符串里含 "SourceOf",被误判成已有覆盖。故本类为首次直接覆盖。
 */
class ProvidersSourceOfTest {

    /** 无有效模型名时只能说"未知",不能编一个来源。 */
    @Test
    void blankEffectiveModelIsUnknown() {
        assertEquals("未知", Providers.sourceOf(null, "jcc-model", "ANTHROPIC_MODEL=x"));
        assertEquals("未知", Providers.sourceOf("", "jcc-model", "x"));
        assertEquals("未知", Providers.sourceOf("   ", "jcc-model", "x"),
                "纯空白视为无有效模型名");
    }

    /** 命中 JCC_MODEL —— 中立默认变量优先于各家 *_MODEL。 */
    @Test
    void matchesJccModel() {
        assertEquals("环境变量 JCC_MODEL",
                Providers.sourceOf("claude-opus-5", "claude-opus-5", null));
    }

    /** 未命中 JCC_MODEL 时才看各家 *_MODEL。 */
    @Test
    void fallsBackToProviderModel() {
        assertEquals("环境变量 *_MODEL",
                Providers.sourceOf("gpt-4o", null, "gpt-4o"));
        assertEquals("环境变量 *_MODEL",
                Providers.sourceOf("gpt-4o", "some-other-model", "gpt-4o"),
                "JCC_MODEL 不匹配时应继续看 *_MODEL,而不是直接判给 CLI");
    }

    /** 两个环境变量都与生效值不同 → 只可能是 --model 或内置默认。 */
    @Test
    void unknownOriginIsCliOrBuiltinDefault() {
        assertEquals("--model 或内置默认",
                Providers.sourceOf("claude-sonnet-5", "jcc-other", "provider-other"));
        assertEquals("--model 或内置默认",
                Providers.sourceOf("claude-sonnet-5", null, null));
    }

    /** 比较前 strip:带空白的变量值应当视为匹配,否则 /doctor 会误导人。 */
    @Test
    void comparisonIgnoresSurroundingWhitespace() {
        assertEquals("环境变量 JCC_MODEL",
                Providers.sourceOf("claude-opus-5", "  claude-opus-5  ", null));
        assertEquals("环境变量 *_MODEL",
                Providers.sourceOf("claude-opus-5", "  ", "claude-opus-5 "),
                "空白的 JCC_MODEL 应被跳过,而不是因 strip 后为空误判");
    }

    /** JCC_MODEL 与 *_MODEL 都等于生效值时,按既定优先级报 JCC_MODEL。 */
    @Test
    void jccModelWinsWhenBothMatch() {
        assertEquals("环境变量 JCC_MODEL",
                Providers.sourceOf("claude-opus-5", "claude-opus-5", "claude-opus-5"),
                "两者都匹配时应按优先级报 JCC_MODEL(方法内先判 JCC_MODEL)");
    }
}