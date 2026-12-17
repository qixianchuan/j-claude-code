package dev.jclaudecode.llm;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 32 批：{@link Providers} 环境解析纯函数测试（覆盖此前无法注入的 fromEnv 分支）。
 *
 * <p>此前 {@code ProvidersTest} 明确记录 fromEnv 分支受 JVM 环境变量限制无法覆盖，
 * 覆盖率仅 62.3%、定向 PIT 21/33（64%）。本批把 provider 选择、规范化、预检、模型优先级
 * 抽成包内 {@code resolve(Map, modelOverride)}，生产仍传 {@code System.getenv()}，行为不变。
 */
class ProvidersResolveTest {

    @Test
    void missingOrBlankProviderDefaultsToAnthropic() {
        Providers.Selection missing = Providers.resolve(
                Map.of("ANTHROPIC_API_KEY", "sk-ant"), null);
        assertEquals("anthropic", missing.provider());
        assertNull(missing.model());

        Providers.Selection blank = Providers.resolve(
                Map.of("JCC_PROVIDER", "   ", "ANTHROPIC_API_KEY", "sk-ant"), null);
        assertEquals("anthropic", blank.provider());
    }

    @Test
    void providerNameIsTrimmedLowercasedAndAliasesAccepted() {
        assertEquals("claude", Providers.resolve(
                Map.of("JCC_PROVIDER", "  Claude  ", "ANTHROPIC_API_KEY", "sk-ant"), null).provider());
        assertEquals("openai", Providers.resolve(
                Map.of("JCC_PROVIDER", "OpenAI", "OPENAI_API_KEY", "sk-oai"), null).provider());
        assertEquals("openai-compatible", Providers.resolve(
                Map.of("JCC_PROVIDER", "OPENAI-COMPATIBLE", "OPENAI_API_KEY", "sk-oai"), null).provider());
    }

    @Test
    void unknownProviderFailsFastWithSupportedHint() {
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> Providers.resolve(Map.of("JCC_PROVIDER", "  Gemini "), null));
        assertTrue(ex.getMessage().contains("未知 provider: gemini"), ex.getMessage());
        assertTrue(ex.getMessage().contains("anthropic | openai"), ex.getMessage());
    }

    @Test
    void missingOrBlankKeyMentionsProviderKeyAndExistingKeyHint() {
        IllegalStateException missing = assertThrows(IllegalStateException.class,
                () -> Providers.resolve(Map.of("JCC_PROVIDER", "openai"), null));
        assertTrue(missing.getMessage().contains("JCC_PROVIDER=openai 需要 OPENAI_API_KEY"),
                missing.getMessage());
        assertTrue(missing.getMessage().contains("(未检测到任何 *_API_KEY)"), missing.getMessage());

        IllegalStateException blank = assertThrows(IllegalStateException.class,
                () -> Providers.resolve(Map.of("JCC_PROVIDER", "openai", "OPENAI_API_KEY", "   "), null));
        assertTrue(blank.getMessage().contains("需要 OPENAI_API_KEY"), blank.getMessage());

        IllegalStateException withOther = assertThrows(IllegalStateException.class,
                () -> Providers.resolve(Map.of(
                        "JCC_PROVIDER", "openai",
                        "ANTHROPIC_API_KEY", "sk-ant",
                        "BROKEN_API_KEY", "  "), null));
        assertTrue(withOther.getMessage().contains("(检测到 ANTHROPIC_API_KEY)"),
                withOther.getMessage());
        assertFalse(withOther.getMessage().contains("BROKEN_API_KEY"),
                "空白值不算已检测到: " + withOther.getMessage());
    }

    @Test
    void modelPrecedenceIsCliThenJccModelThenNull() {
        Map<String, String> withJccModel = Map.of(
                "JCC_PROVIDER", "openai",
                "OPENAI_API_KEY", "sk-oai",
                "JCC_MODEL", "  jcc-model  ");

        assertEquals(new Providers.Selection("openai", "cli-model"),
                Providers.resolve(withJccModel, " cli-model "), "--model 优先并 strip");
        assertEquals(new Providers.Selection("openai", "jcc-model"),
                Providers.resolve(withJccModel, null), "无 CLI 时用 JCC_MODEL");
        assertEquals(new Providers.Selection("openai", "jcc-model"),
                Providers.resolve(withJccModel, "   "), "空白 CLI 不覆盖 JCC_MODEL");
        assertEquals(new Providers.Selection("openai", null),
                Providers.resolve(Map.of("JCC_PROVIDER", "openai", "OPENAI_API_KEY", "sk-oai"), null),
                "两者都缺时返回 null 交给各家 *_MODEL/默认");
    }
}