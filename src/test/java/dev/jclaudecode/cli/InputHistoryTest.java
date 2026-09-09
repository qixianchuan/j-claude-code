package dev.jclaudecode.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * REPL 输入历史测试(notes/281 G50,round 344):InputHistory 持久化契约——
 * 追加/回看/空行忽略/失败容错/零操作实例。
 */
class InputHistoryTest {

    @TempDir
    Path dir;

    @Test
    void appendAndReadBackInOrder() throws Exception {
        Path file = dir.resolve("history");
        InputHistory h = new InputHistory(file);
        h.append("第一句");
        h.append("第二句");
        List<String> recent = h.recent(10);
        assertEquals(List.of("第一句", "第二句"), recent, "按时间正序返回");
        assertTrue(Files.exists(file), "历史文件应已创建");
    }

    @Test
    void recentRespectsLimit() throws Exception {
        Path file = dir.resolve("history");
        InputHistory h = new InputHistory(file);
        for (int i = 1; i <= 25; i++) {
            h.append("cmd-" + i);
        }
        List<String> recent = h.recent(20);
        assertEquals(20, recent.size(), "最多返回 20 条");
        assertEquals("cmd-6", recent.get(0), "应从第 6 条起(时间正序取尾)");
        assertEquals("cmd-25", recent.get(19));
    }

    @Test
    void blankLinesIgnored() throws Exception {
        Path file = dir.resolve("history");
        InputHistory h = new InputHistory(file);
        h.append("  ");
        h.append(null);
        h.append("有效行");
        assertEquals(List.of("有效行"), h.recent(10), "空白/null 不入历史");
    }

    @Test
    void missingFileReturnsEmpty() {
        InputHistory h = new InputHistory(dir.resolve("not-exist"));
        assertTrue(h.recent(5).isEmpty(), "历史文件不存在应返回空而非抛错");
    }

    @Test
    void disabledInstanceIsNoOp() {
        InputHistory h = InputHistory.disabled();
        h.append("不应落盘");
        assertTrue(h.recent(5).isEmpty(), "disabled 实例零操作(headless/测试路径)");
    }

    @Test
    void nonPositiveLimitReturnsEmpty() throws Exception {
        Path file = dir.resolve("history");
        InputHistory h = new InputHistory(file);
        h.append("x");
        assertTrue(h.recent(0).isEmpty(), "n<=0 返回空");
        assertTrue(h.recent(-1).isEmpty(), "n<0 返回空");
    }
}
