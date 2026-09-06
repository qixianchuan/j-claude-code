package dev.jclaudecode.llm;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Provider 模型字段与显式创建测试(notes/14):info().model() 供 session_meta 落盘用。 */
class ProviderInfoTest {

    @Test
    void anthropicCreateCarriesModelIntoInfo() {
        AnthropicProvider provider = AnthropicProvider.create("sk-test", "claude-my-model");
        ProviderInfo info = provider.info();
        assertEquals("anthropic", info.id());
        assertEquals("claude-my-model", info.model());
        assertEquals("Anthropic (claude-my-model)", info.displayName());
    }

    @Test
    void openaiCreateDefaultsModelAndCarriesOverride() {
        OpenAICompatProvider provider = OpenAICompatProvider.create("sk-test", null, "my-endpoint-model");
        ProviderInfo info = provider.info();
        assertEquals("openai-compatible", info.id());
        assertEquals("my-endpoint-model", info.model());
        // null model → 默认值
        assertEquals("gpt-4o-mini", OpenAICompatProvider.create("sk-test", null, null).info().model());
    }
}