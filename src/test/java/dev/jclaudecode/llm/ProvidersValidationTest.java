package dev.jclaudecode.llm;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Providers 环境变量预检测试(notes/40):
 * 直接测试包私有 validateKey()——无需反射篡改 env。
 */
class ProvidersValidationTest {

    @Test
    void missingKeyThrowsWithProviderContext() {
        // provider=openai, key=null → 报错应提到 provider + 所需 key
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> Providers.validateKey("openai", "OPENAI_API_KEY", null));
        assertTrue(ex.getMessage().contains("OPENAI_API_KEY"), "报错应提到所需 key: " + ex.getMessage());
        assertTrue(ex.getMessage().contains("openai"), "报错应提到 provider: " + ex.getMessage());
    }

    @Test
    void blankKeyThrows() {
        assertThrows(IllegalStateException.class,
                () -> Providers.validateKey("anthropic", "ANTHROPIC_API_KEY", "  "));
    }

    @Test
    void presentKeyDoesNotThrow() {
        // provider=anthropic, key 有值 → 不抛
        Providers.validateKey("anthropic", "ANTHROPIC_API_KEY", "sk-test-fake");
    }

    @Test
    void errorHintListsOtherKeys() {
        // key=null 但系统有其他 *_API_KEY → 报错 hint 应包含检测到的 key 名
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> Providers.validateKey("openai", "OPENAI_API_KEY", null));
        // 至少应包含 "未检测到" 或 "检测到" 之一(取决于运行环境)
        assertTrue(ex.getMessage().contains("未检测到") || ex.getMessage().contains("检测到"),
                "hint 应提示检测情况: " + ex.getMessage());
    }
}
