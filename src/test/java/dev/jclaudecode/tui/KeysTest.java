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
}
