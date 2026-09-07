package dev.jclaudecode.tui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * /theme 参数解析测试(notes/46 D5):
 * plain/default 忽略大小写切换;无参/空白/未知 → null 不切换。
 */
class ThemeCommandTest {

    @Test
    void plainArgReturnsPlainPalette() {
        Palette p = Fullscreen.themeFor("plain");
        assertNotNull(p);
        assertTrue(p.toolColor().isEmpty(), "plain 主题工具色应为空(不着色)");
    }

    @Test
    void plainArgIsCaseInsensitive() {
        Palette lower = Fullscreen.themeFor("PLAIN");
        Palette upper = Fullscreen.themeFor("Plain");
        assertNotNull(lower);
        assertNotNull(upper);
        assertEquals(lower, upper, "大小写不同应解析到同一主题");
    }

    @Test
    void defaultArgReturnsDefaults() {
        Palette p = Fullscreen.themeFor("default");
        assertNotNull(p);
        assertEquals(Palette.defaults(), p);
    }

    @Test
    void nullAndBlankArgsReturnNull() {
        assertNull(Fullscreen.themeFor(null), "无参应返回 null(不切换)");
        assertNull(Fullscreen.themeFor("  "), "空白参数应返回 null");
    }

    @Test
    void unknownArgReturnsNull() {
        assertNull(Fullscreen.themeFor("solarized"), "未知主题应返回 null(不切换)");
    }
}
