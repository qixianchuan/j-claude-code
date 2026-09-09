package dev.jclaudecode.tool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TruncateService 测试(FR-16 / notes/39):
 * relativePath 辅助方法 + 截断基本行为。
 */
class TruncateServiceTest {

    @TempDir
    Path tmpDir;

    @Test
    void relativePathUnderCwd() {
        Path full = tmpDir.resolve("sub/file.txt");
        String result = TruncateService.relativePath(full, tmpDir);
        // Windows 用 \ ,Linux 用 / ;只检查路径末尾一致
        assertTrue(result.endsWith("sub/file.txt") || result.endsWith("sub\\file.txt"),
                "相对路径应以 sub/file.txt 结尾,实际: " + result);
    }

    @Test
    void relativePathOutsideCwdReturnsAbsolute() {
        Path outside = Path.of("/other/dir/file.txt");
        assertEquals(outside.toString(), TruncateService.relativePath(outside, tmpDir));
    }

    @Test
    void relativePathNullFullReturnsEmpty() {
        assertEquals("", TruncateService.relativePath(null, tmpDir));
    }

    @Test
    void relativePathNullCwdReturnsAbsolute() {
        Path full = tmpDir.resolve("a.txt");
        assertEquals(full.toString(), TruncateService.relativePath(full, null));
    }

    @Test
    void truncateKeepsShortContent() {
        TruncateService.Result result = TruncateService.truncate("hello", 100);
        assertFalse(result.truncated());
        assertEquals("hello", result.content());
    }

    @Test
    void truncateCutsLongContent() {
        String longText = "x".repeat(1000);
        TruncateService.Result result = TruncateService.truncate(longText, 100);
        assertTrue(result.truncated());
        // content() 包含截断后内容 + 标注 "[内容过长,已截断]";前100字符是原始截断部分
        assertTrue(result.content().startsWith("x".repeat(100)));
        assertTrue(result.content().contains("已截断"));
    }

    @Test
    void truncateNullReturnsEmpty() {
        TruncateService.Result result = TruncateService.truncate(null, 100);
        assertFalse(result.truncated());
        assertEquals("", result.content());
    }

    @Test
    void zeroMaxCharsFallsBackToDefaultLimit() {
        // G33 闭环(notes/215,round 279):maxChars<=0 → DEFAULT_MAX_CHARS(30k);
        // BashTool/ReadTool/RepoMapTool 三处调用都传 0,依赖此分支
        String withinDefault = "x".repeat((int) (TruncateService.DEFAULT_MAX_CHARS - 1));
        TruncateService.Result ok = TruncateService.truncate(withinDefault, 0);
        assertFalse(ok.truncated(), "30k 以内不应截断");

        TruncateService.Result cut = TruncateService.truncate("y".repeat(40_000), 0);
        assertTrue(cut.truncated(), "超 30k 默认上限应截断");
        assertTrue(cut.content().startsWith("y".repeat((int) TruncateService.DEFAULT_MAX_CHARS)));
    }
}
