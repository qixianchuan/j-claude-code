package dev.jclaudecode.tui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 消息区块的内存上限(审查阶段 2 回归)。
 *
 * <p>{@code UiState.blocks} 此前既无上限、也从不 clear/remove,而 TUI 是典型的长驻进程。
 * 更别扭的是<b>上下文压缩本该顺手收掉它却没收</b>:{@code Session.compact()} 会
 * {@code messages.clear()} 并重写 transcript,{@code Fullscreen.onCompaction} 却只追加
 * 一行"已压缩"提示。会话为省 token 已经丢弃的旧消息,仍被 TUI 全量攥在堆里;
 * 用户往上滚动看到的内容也与实际会话状态对不上。
 *
 * <p>本测试锁定:超过 {@link UiState#MAX_BLOCKS} 后,最旧的块被丢弃、总数不越界。
 * 与 {@code UiState.addToolEvent} 的 50 条上限同款做法。
 */
class UiStateBlockCapTest {

    private static UiState stateWithBlocks(int n) {
        UiState s = new UiState();
        for (int i = 0; i < n; i++) {
            s.appendBlock(UiState.Block.of("m" + i, Tui.CYAN, "line-" + i));
        }
        return s;
    }

    @Test
    void blocksStayUnderCap() {
        UiState s = stateWithBlocks(UiState.MAX_BLOCKS + 50);

        assertEquals(UiState.MAX_BLOCKS, s.blocks.size(),
                "区块数不得越过上限(否则长驻 TUI 内存单调增长)");
    }

    @Test
    void trimmingKeepsTheNewestBlocks() {
        UiState s = stateWithBlocks(UiState.MAX_BLOCKS + 50);

        String newest = s.blocks.get(s.blocks.size() - 1).title();
        String oldest = s.blocks.get(0).title();

        assertTrue(newest.endsWith(String.valueOf(UiState.MAX_BLOCKS + 49)),
                "最新一块必须保留,实际末尾是:" + newest);
        assertTrue(oldest.startsWith("m"), "最旧的应被丢弃,实际开头是:" + oldest);
        // 被裁掉的应是编号 0..49,故现存最旧的一块是 m50
        assertEquals("m50", oldest, "应恰好丢掉最早追加的那 50 块");
    }

    @Test
    void underCapKeepsEverything() {
        UiState s = stateWithBlocks(5);

        assertEquals(5, s.blocks.size());
        assertEquals("m0", s.blocks.get(0).title(), "未达上限时不应丢弃任何块");
    }

    @Test
    void scrollStillSentinelledAfterTrim() {
        UiState s = stateWithBlocks(UiState.MAX_BLOCKS + 10);
        assertEquals(Integer.MAX_VALUE, s.scroll,
                "裁剪不应影响追加后滚到底的哨兵值(越界由 Layout 钳位)");
    }
}
