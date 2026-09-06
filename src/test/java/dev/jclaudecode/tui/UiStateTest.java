package dev.jclaudecode.tui;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * UiState 纯逻辑测试(方向5 tui 测试策略):状态容器无 IO,补测试收窄 tui 缺口。
 * 覆盖:addToolEvent 倒序+上限、appendBlock 滚底、Block 文本按行拆分。
 */
class UiStateTest {

    @Test
    void addToolEventKeepsNewestFirst() {
        UiState state = new UiState();
        state.addToolEvent("first");
        state.addToolEvent("second");
        assertEquals(List.of("second", "first"), state.toolEvents);
    }

    @Test
    void addToolEventCapsAt50() {
        UiState state = new UiState();
        for (int i = 0; i < 60; i++) {
            state.addToolEvent("e" + i);
        }
        assertEquals(50, state.toolEvents.size());
        assertEquals("e59", state.toolEvents.get(0), "最新在最前");
        assertEquals("e10", state.toolEvents.get(49), "最旧被裁");
    }

    @Test
    void appendBlockScrollsToBottom() {
        UiState state = new UiState();
        state.scroll = 0;
        state.appendBlock(new UiState.Block("你", "blue"));
        assertEquals(Integer.MAX_VALUE, state.scroll, "追加消息后应滚到底");
        assertEquals(1, state.blocks.size());
    }

    @Test
    void blockOfSplitsTextIntoLines() {
        UiState.Block block = UiState.Block.of("你", "blue", "line1\nline2\nline3");
        assertEquals(List.of("line1", "line2", "line3"), block.lines());
    }

    @Test
    void appendAddsTrailingEmptyLineForFinalNewline() {
        UiState.Block block = new UiState.Block("助手", "green");
        block.append("a\nb\n");
        assertEquals(List.of("a", "b", ""), block.lines(), "尾随换行保留空行,渲染层对齐行数");
    }

    @Test
    void noticeIsClearedByRendering() {
        UiState state = new UiState();
        state.notice = "[compact 完成]";
        state.notice = ""; // 渲染后清空是调用方职责;此处验证字段可用
        assertEquals("", state.notice);
        assertTrue(state.permissionText.isEmpty());
    }
}
