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

    @Test
    void themeNameMapsToolColorToPlainOrDefault() {
        // G27 闭环(notes/203,round 266):三处内联三元收敛后的纯函数断言
        assertEquals("plain", Fullscreen.themeName(Palette.plain()), "toolColor 空 → plain");
        assertEquals("default", Fullscreen.themeName(Palette.defaults()), "toolColor 非空 → default");
        assertEquals("default", Fullscreen.themeName(Palette.fromEnv()), "env 主题非 plain 即 default");
    }
}
