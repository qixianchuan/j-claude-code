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

    @Test
    void truncationNeverSplitsSurrogatePair() {
        // R542(P2-4)：旧实现按 char 下标 substring。实测“10 个 x + 1 个 emoji + tail”截到
        // limit=11 会留下一个孤立高位代理，UTF-8 编码器明确拒绝该串 —— 而这段文本会作为
        // tool_result 写进会话并再次序列化发出（乱码而非报错）。
        String emoji = "\uD83D\uDE00";                        // 😀，占两个 char
        String content = "xxxxxxxxxx" + emoji + "tail";
        String cut = TruncateService.truncate(content, 11).content();
        assertFalse(Character.isHighSurrogate(cut.charAt(cut.length() - 1)),
                "截断结果不得以孤立高位代理结尾");
        assertTrue(java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(cut),
                "截断结果必须可被 UTF-8 编码（缺陷在则此断言必红）");
        assertEquals("xxxxxxxxxx", TruncateService.safeCut(content, 11), "半个代理对要整体回退");
        assertEquals("xxxxxxxxxx" + emoji, TruncateService.safeCut(content, 12), "整个代理对要么全左");
        assertEquals("", TruncateService.safeCut(null, 5), "null 按空串处理不抛");
    }

    @Test
    void tailKeepsSuffixWithoutSplittingSurrogatePair() {
        // R546：safeTail 是 safeCut 的对偶 —— “只留末尾”同样会切在代理对中间，
        // 留下半个**低位**代理（开头那个字符不可编码）。触发方：TestsPassValidator 的验证输出尾部。
        String emoji = "\uD83D\uDE00";
        String s = "head" + emoji + "tail";                      // len = 4 + 2 + 4 = 10
        assertEquals("tail", TruncateService.safeTail(s, 4), "整好落在代理对之后，不涉切点对齐");
        String tail4 = TruncateService.safeTail(s, 5);            // 从 index 5 起 —— 正落代理对中间
        assertFalse(Character.isLowSurrogate(tail4.charAt(0)),
                "后缀不得以孤立低位代理开头，实际: " + (int) tail4.charAt(0));
        assertTrue(java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(tail4),
                "尾部截断结果必须可被 UTF-8 编码");
        assertEquals(s, TruncateService.safeTail(s, 99), "未超限原样返回");
        assertEquals("", TruncateService.safeTail(null, 5), "null 按空串处理");
        assertEquals("", TruncateService.safeTail(s, 0), "keep<=0 返回空串不抛");
    }
}
