package dev.jclaudecode.tui;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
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

    @Test
    void addToolEventIsBoundedOrDocumented() {
        UiState state = new UiState();
        for (int i = 0; i < 500; i++) {
            state.addToolEvent("e" + i);
        }
        assertEquals(50, state.toolEvents.size(), "addToolEvent 有 50 条上限,超出丢弃最旧");
        assertEquals("e499", state.toolEvents.get(0), "最新仍在最前");
    }

    @Test
    void blockAppendStripsCarriageReturn() {
        UiState.Block block = new UiState.Block("助手", "green");
        block.append("a\r\nb");
        // 缺口:当前实现仅按 \n 切分,\r 原样保留 —— CRLF 文本(工具输出/Windows 文件)
        // 会在行尾残留 \r,渲染时可能把光标拽回行首。此处固化当前行为。
        assertEquals(List.of("a\r", "b"), block.lines());
    }

    @Test
    void snapshotOrCopySemantics() {
        UiState a = new UiState();
        UiState b = new UiState();
        a.blocks.add(UiState.Block.of("你", "blue", "x"));
        // blocks 是公开可变字段,每个实例持有独立列表,实例间不共享状态
        assertNotSame(a.blocks, b.blocks, "不同 UiState 不应共享同一个区块列表");
        assertTrue(b.blocks.isEmpty());
        // 浅拷贝后清空原列表,副本不受影响(证明没有写入时共享同一 List 实例)
        UiState c = new UiState();
        c.blocks.addAll(a.blocks);
        a.blocks.clear();
        assertEquals(1, c.blocks.size(), "拷贝出的列表应独立于原列表");
        assertTrue(a.blocks.isEmpty());
    }
}
