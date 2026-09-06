package dev.jclaudecode.tui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 主题测试(SP2c):default/plain 两档色板差异。 */
class PaletteTest {

    @Test
    void defaultHasColoredRolesPlainHasNone() {
        assertEquals(Tui.CYAN, Palette.defaults().userColor());
        assertEquals(Tui.MAGENTA, Palette.defaults().assistantColor());
        assertEquals("", Palette.plain().userColor(), "plain 主题应去掉前景色");
        assertEquals("", Palette.plain().assistantColor());
    }

    @Test
    void plainLayoutHasNoBlockColors() {
        UiState s = new UiState();
        s.blocks.add(UiState.Block.of("你", Tui.CYAN, "hello"));
        Layout.Frame frame = Layout.compose(8, 40, s, true, Palette.plain());
        String userRow = frame.rows().get(1);
        assertTrue(userRow.contains("┌─ 你"), "plain 仍保留区块标题");
        assertTrue(!userRow.contains("\u001B[36m"), "plain 主题用户块不应带青色");
    }

    @Test
    void defaultThemeKeepsColors() {
        UiState s = new UiState();
        s.blocks.add(UiState.Block.of("你", Tui.CYAN, "hi"));
        Layout.Frame frame = Layout.compose(8, 40, s, true, Palette.defaults());
        assertTrue(frame.rows().get(1).contains("\u001B[36m"), "默认主题用户块应带青色");
    }

    @Test
    void plainIsDistinctFromDefault() {
        assertNotEquals(Palette.defaults(), Palette.plain());
    }
}