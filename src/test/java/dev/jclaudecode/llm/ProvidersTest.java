package dev.jclaudecode.llm;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
}
