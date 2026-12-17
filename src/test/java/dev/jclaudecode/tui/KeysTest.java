package dev.jclaudecode.tui;

import org.jline.utils.NonBlockingReader;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.PipedReader;
import java.io.PipedWriter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 全屏键解析测试(ADR-008 §1):字符/Enter/退格/方向/翻页/控制键。 */
class KeysTest {

    private static NonBlockingReader readerWith(String text) throws IOException {
        PipedWriter writer = new PipedWriter();
        PipedReader pipe = new PipedReader(writer);
        writer.write(text);
        writer.close();
        // jline 的 InputStreamReader 风格适配:这里直接用引用 reader 的实现反而简单 —— 手写最小 NonBlockingReader
        return new StringFeed(pipe);
    }

    /** 最小 NonBlockingReader:从 char 流投喂,read(short) 直接返回(不真正超时)。 */
    private static final class StringFeed extends NonBlockingReader {
        private final java.io.Reader delegate;

        StringFeed(java.io.Reader delegate) {
            this.delegate = delegate;
        }

        @Override
        public int readBuffered(char[] cbuf, int off, int len, long timeout) throws IOException {
            int c = delegate.read(); // 测试流无真实超时;blocking 读单个字符
            if (c == -1) {
                return -1;
            }
            cbuf[off] = (char) c;
            return 1;
        }

        @Override
        protected int read(long timeout, boolean isPeek) throws IOException {
            int c = delegate.read();
            return c == -1 ? EOF : c;
        }

        @Override
        public void shutdown() {
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }
    }

    @Test
    void charsAndEnter() throws Exception {
        NonBlockingReader reader = readerWith("hi\r");
        assertEquals(new Keys.Key(Keys.Type.CHAR, 'h'), Keys.read(reader));
        assertEquals(new Keys.Key(Keys.Type.CHAR, 'i'), Keys.read(reader));
        assertEquals(new Keys.Key(Keys.Type.ENTER, 0), Keys.read(reader));
    }

    @Test
    void arrowAndPageKeys() throws Exception {
        NonBlockingReader reader = readerWith("\u001B[A\u001B[B\u001B[5~\u001B[6~");
        assertEquals(new Keys.Key(Keys.Type.UP, 0), Keys.read(reader));
        assertEquals(new Keys.Key(Keys.Type.DOWN, 0), Keys.read(reader));
        assertEquals(new Keys.Key(Keys.Type.PAGE_UP, 0), Keys.read(reader));
        assertEquals(new Keys.Key(Keys.Type.PAGE_DOWN, 0), Keys.read(reader));
    }

    @Test
    void homeEndAndCursorArrows() throws Exception {
        NonBlockingReader reader = readerWith("\u001B[H\u001B[F\u001B[C\u001B[D");
        assertEquals(new Keys.Key(Keys.Type.HOME, 0), Keys.read(reader));
        assertEquals(new Keys.Key(Keys.Type.END, 0), Keys.read(reader));
        assertEquals(new Keys.Key(Keys.Type.RIGHT, 0), Keys.read(reader));
        assertEquals(new Keys.Key(Keys.Type.LEFT, 0), Keys.read(reader));
    }

    @Test
    void controlKeys() throws Exception {
        NonBlockingReader reader = readerWith("\u0003\u007f\b");
        assertEquals(new Keys.Key(Keys.Type.CTRL_C, 0), Keys.read(reader));
        assertEquals(new Keys.Key(Keys.Type.BACKSPACE, 0), Keys.read(reader));
        assertEquals(new Keys.Key(Keys.Type.BACKSPACE, 0), Keys.read(reader));
    }

    @Test
    void ctrlUClearsLine() throws Exception {
        NonBlockingReader reader = readerWith("\u0015");
        assertEquals(new Keys.Key(Keys.Type.CTRL_U, 0), Keys.read(reader));
    }

    @Test
    void loneEscapeIsEscape() throws Exception {
        NonBlockingReader reader = readerWith("\u001B");
        Keys.Key key = Keys.read(reader);
        // 超时分支在流端被 EOF 触发;-1 → ESC
        assertEquals(Keys.Type.ESC, key.type());
    }

    @Test
    void cjkCharPassesThrough() throws Exception {
        NonBlockingReader reader = readerWith("\u4f60\u597d"); // 你好(构造 char 直接写)
        assertEquals(new Keys.Key(Keys.Type.CHAR, '你'), Keys.read(reader));
        assertEquals(new Keys.Key(Keys.Type.CHAR, '好'), Keys.read(reader));
    }

    // ---- notes/338 修 P1:带参数的 CSI 序列(Delete/Home/End 替代写法) ----

    @Test
    void deleteKeyIsDeleteNotEscape() throws Exception {
        // 回归点:ESC[3~ 曾把 '3' 落进 default 返回裸 ESC,非 busy 时直接退出应用,
        // 残下的 '~' 还会被当普通字符插进输入框
        NonBlockingReader reader = readerWith("\u001B[3~");
        assertEquals(new Keys.Key(Keys.Type.DELETE, 0), Keys.read(reader));
        // 序列必须被完整吃掉:后面紧跟的字符才是下一个键,不能吞掉也不该残留 '~'
        NonBlockingReader reader2 = readerWith("\u001B[3~ab");
        assertEquals(new Keys.Key(Keys.Type.DELETE, 0), Keys.read(reader2));
        assertEquals(new Keys.Key(Keys.Type.CHAR, 'a'), Keys.read(reader2), "序列后不得残留 '~'");
    }

    @Test
    void parameterizedHomeEndAndPaging() throws Exception {
        assertEquals(new Keys.Key(Keys.Type.HOME, 0), Keys.read(readerWith("\u001B[1~")));
        assertEquals(new Keys.Key(Keys.Type.HOME, 0), Keys.read(readerWith("\u001B[7~")));
        assertEquals(new Keys.Key(Keys.Type.END, 0), Keys.read(readerWith("\u001B[4~")));
        assertEquals(new Keys.Key(Keys.Type.END, 0), Keys.read(readerWith("\u001B[8~")));
        assertEquals(new Keys.Key(Keys.Type.PAGE_UP, 0), Keys.read(readerWith("\u001B[5~")));
        assertEquals(new Keys.Key(Keys.Type.PAGE_DOWN, 0), Keys.read(readerWith("\u001B[6~")));
    }

    @Test
    void unknownCsiSwallowedInsteadOfBecomingEscape() throws Exception {
        // Insert(ESC[2~) 未接入动作,但绝不能退化成 ESC——那等于"按一下就退出应用"
        assertEquals(new Keys.Key(Keys.Type.IGNORE, 0), Keys.read(readerWith("\u001B[2~")));
        // 带修饰的序列(如 ESC[1;5A = Ctrl+Up)整段吞掉
        assertEquals(new Keys.Key(Keys.Type.IGNORE, 0), Keys.read(readerWith("\u001B[1;5A")));
        assertEquals(new Keys.Key(Keys.Type.IGNORE, 0), Keys.read(readerWith("\u001B[99X")));
    }

    @Test
    void unknownSs3Swallowed() throws Exception {
        assertEquals(new Keys.Key(Keys.Type.IGNORE, 0), Keys.read(readerWith("\u001BOP")));
        assertEquals(new Keys.Key(Keys.Type.UP, 0), Keys.read(readerWith("\u001BOA")));
    }


    @Test
    void altEnterIsParsedAsLineBreakKey() throws Exception {
        Keys.Key key = Keys.read(readerWith("\u001B\r"));
        assertEquals(Keys.Type.ALT_ENTER, key.type(), "ESC CR 应解析为 Alt+Enter(输入内换行)");
        Keys.Key altLf = Keys.read(readerWith("\u001B\n"));
        assertEquals(Keys.Type.ALT_ENTER, altLf.type(), "ESC LF 同样判为 Alt+Enter");
    }

    @Test
    void bracketedPasteIsCollectedWithLiteralContent() throws Exception {
        // 多行 + 类序列字面量一起进 payload;换行不得触发 ENTER
        Keys.Key key = Keys.read(readerWith("\u001B[200~abc\ndef\u001B[3~ghi\u001B[201~"));
        assertEquals(Keys.Type.PASTE, key.type());
        assertEquals("abc\ndef\u001B[3~ghi", key.payload(),
                "粘贴内容按字面量收集(未匹配的 CSI 序列原样保留)");
    }

    @Test
    void unterminatedPasteReturnsCollectedPart() throws Exception {
        // 终端异常/流中断:返回已收集部分,不无限阻塞
        Keys.Key key = Keys.read(readerWith("\u001B[200~partial-content"));
        assertEquals(Keys.Type.PASTE, key.type());
        assertTrue(key.payload().startsWith("partial-content"), "应返回已收集部分: " + key.payload());
    }

    // ---------- 第 35 批：Keys 超时/控制键/截断 CSI/粘贴边界 ----------

    private static NonBlockingReader readerOf(String text) {
        return new StringFeed(new java.io.StringReader(text));
    }

    /** 按给定码点序列投喂;耗尽后持续返回 tail(-1 EOF 或 -2 超时)。 */
    private static final class CodeFeed extends NonBlockingReader {
        private final int[] codes;
        private final int tail;

        CodeFeed(int tail, int... codes) {
            this.codes = codes;
            this.tail = tail;
        }

        @Override
        public int readBuffered(char[] cbuf, int off, int len, long timeout) {
            int c = next();
            if (c == -1 || c == -2) {
                return c;
            }
            cbuf[off] = (char) c;
            return 1;
        }

        @Override
        protected int read(long timeout, boolean isPeek) {
            return next();
        }

        private int idx;
        private int next() {
            return idx < codes.length ? codes[idx++] : tail;
        }

        @Override
        public void shutdown() {
        }

        @Override
        public void close() {
        }
    }

    private static CodeFeed codes(int tail, String text) {
        int[] arr = text.codePoints().toArray();
        return new CodeFeed(tail, arr);
    }

    @Test
    void timeoutAndEofReturnNull() throws Exception {
        assertNull(Keys.read(new CodeFeed(-2)), "首字节超时(-2)返回 null");
        assertNull(Keys.read(readerOf("")), "首字节 EOF(-1)返回 null");
    }

    @Test
    void lfTabCtrlLAndTrailingEscape() throws Exception {
        NonBlockingReader reader = readerOf("\n\t\u000c");
        assertEquals(new Keys.Key(Keys.Type.ENTER, 0), Keys.read(reader), "LF 也是 Enter");
        assertEquals(new Keys.Key(Keys.Type.TAB, 0), Keys.read(reader));
        assertEquals(new Keys.Key(Keys.Type.CTRL_L, 0), Keys.read(reader));

        assertEquals(new Keys.Key(Keys.Type.ESC, 0), Keys.read(readerOf("\u001BX")),
                "ESC 后非 [ / O 的未知字节退化为 ESC");
        assertEquals(new Keys.Key(Keys.Type.ESC, 0), Keys.read(readerOf("\u001B[")),
                "CSI 只有前缀就 EOF 时返回 ESC，而不是 IGNORE/null");
    }

    @Test
    void csiParameterBoundariesConsumeWholeSequence() throws Exception {
        // 起点/终点数字 '0' 与 '9' 必须进入参数收集而不是落到无参分支残留 '~'
        NonBlockingReader r0 = readerOf("\u001B[0~x");
        assertEquals(new Keys.Key(Keys.Type.IGNORE, 0), Keys.read(r0));
        assertEquals(new Keys.Key(Keys.Type.CHAR, 'x'), Keys.read(r0), "ESC[0~ 后不应残留 '~'");

        NonBlockingReader r9 = readerOf("\u001B[9~x");
        assertEquals(new Keys.Key(Keys.Type.IGNORE, 0), Keys.read(r9));
        assertEquals(new Keys.Key(Keys.Type.CHAR, 'x'), Keys.read(r9), "ESC[9~ 后不应残留 '~'");

        // 参数中间/末尾的 '0' 与 '9'
        NonBlockingReader rMid0 = readerOf("\u001B[1;0~x");
        assertEquals(new Keys.Key(Keys.Type.IGNORE, 0), Keys.read(rMid0));
        assertEquals(new Keys.Key(Keys.Type.CHAR, 'x'), Keys.read(rMid0), "参数中的 '0' 应被吃掉");

        NonBlockingReader rEnd9 = readerOf("\u001B[0;9~x");
        assertEquals(new Keys.Key(Keys.Type.IGNORE, 0), Keys.read(rEnd9));
        assertEquals(new Keys.Key(Keys.Type.CHAR, 'x'), Keys.read(rEnd9), "参数末尾 '9' 应被吃掉");

        // ';' 分支：ESC[1;5A 后不得残留 ';5A'
        NonBlockingReader rSemi = readerOf("\u001B[1;5Ax");
        assertEquals(new Keys.Key(Keys.Type.IGNORE, 0), Keys.read(rSemi));
        assertEquals(new Keys.Key(Keys.Type.CHAR, 'x'), Keys.read(rSemi), "带分号参数后不应残留 ';5A'");
    }

    @Test
    void pasteHandlesTimeoutTrailingEscapeAndLimit() throws Exception {
        // 粘贴中途超时(-2)：返回已收集部分
        Keys.Key timedOut = Keys.read(codes(-2, "\u001B[200~abc"));
        assertEquals(Keys.Type.PASTE, timedOut.type());
        assertEquals("abc", timedOut.payload());

        // 粘贴内容以孤立 ESC 结尾再 EOF：ESC 原样保留，不能补出 (char)-1
        Keys.Key trailingEsc = Keys.read(readerOf("\u001B[200~abc\u001B"));
        assertEquals(Keys.Type.PASTE, trailingEsc.type());
        assertEquals("abc\u001B", trailingEsc.payload());

        // 粘贴内容中 ESC 后跟普通字符（非 '['）：后续字节应原样保留
        Keys.Key escWithChar = Keys.read(readerOf("\u001B[200~ab\u001BXcd\u001B[201~"));
        assertEquals(Keys.Type.PASTE, escWithChar.type());
        assertEquals("ab\u001BXcd", escWithChar.payload(),
                "ESC 后非 '[' 的下一字节不能被丢弃");

        // 20 万字符上限：达到上限即停止收集，后续字符留给下一次读
        NonBlockingReader big = readerOf("\u001B[200~" + "a".repeat(200_000) + "XYZ");
        Keys.Key capped = Keys.read(big);
        assertEquals(Keys.Type.PASTE, capped.type());
        assertEquals(200_000, capped.payload().length(), "payload 封顶 20 万字符");
        assertEquals(new Keys.Key(Keys.Type.CHAR, 'X'), Keys.read(big), "封顶后剩余字符应留在流中");
    }
}
