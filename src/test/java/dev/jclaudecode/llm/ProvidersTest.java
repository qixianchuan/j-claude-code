package dev.jclaudecode.llm;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Providers 工厂测试(ADR-002)。
 *
 * 说明(已知不可测点):Providers.fromEnv()/fromEnv(String) 的分支完全由环境变量
 * JCC_PROVIDER 决定(String 入参是 modelOverride,不是 provider 名),而 JVM 进程环境变量
 * 在测试中无法可靠改写(Java 21 下 System.getenv 的底层 map 受模块保护)。
 * 因此下面两个用例暂不覆盖,未改主源码加 seam:
 * - unknownProviderThrowsIllegalStateException(JCC_PROVIDER=xxx 时抛 IllegalStateException)
 * - providerLookupIsCaseInsensitive(switch 里 which.trim().toLowerCase() 的大小写无关性)
 */
class ProvidersTest {

    @Test
    void defaultProviderIsAnthropic() {
        assertEquals("anthropic", Providers.DEFAULT_PROVIDER);
    }

    @Test
    void defaultProviderMatchesAnthropicAdapterId() {
        // 默认 provider 与 anthropic 适配器的 id 必须一致,否则 session_meta 落盘会记错来源
        assertEquals(Providers.DEFAULT_PROVIDER,
                AnthropicProvider.create("sk-test", null).info().id());
        assertEquals("openai-compatible",
                OpenAICompatProvider.create("sk-test", null, null).info().id());
    }

    /**
     * notes/379 G64:{@code JCC_MODEL} 此前只写在 {@code --help} 里、源码从不读取——
     * "文档承诺但没实现"属硬伤。本轮落实为中立默认模型名,优先级低于 {@code --model} 旗标、
     * 高于各家 {@code *_MODEL}。这里守护优先级本身(纯函数,不依赖环境变量)。
     */
    @Test
    void modelResolutionPrefersCliFlagThenNeutralEnv() {
        assertEquals("cli-model", Providers.resolveModel("cli-model", "jcc-model"),
                "--model 旗标优先于 JCC_MODEL");
        assertEquals("jcc-model", Providers.resolveModel(null, "jcc-model"),
                "无旗标时用 JCC_MODEL");
        assertEquals("jcc-model", Providers.resolveModel("  ", "jcc-model"),
                "空白旗标按未设置处理");
        assertEquals("cli-model", Providers.resolveModel(" cli-model ", null),
                "旗标两侧空白应被 strip");
    }

    @Test
    void modelResolutionReturnsNullWhenNothingConfigured() {
        assertNull(Providers.resolveModel(null, null),
                "两者都没有时返回 null——交给各家读自己的 *_MODEL 与内置默认");
        assertNull(Providers.resolveModel(" ", "\t"),
                "空白一律按未设置,不得把空白当模型名发出去");
    }
}
