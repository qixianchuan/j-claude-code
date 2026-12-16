package dev.jclaudecode.tool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 14 批（OPEN-ITEMS §2.23）：{@code TestsPassValidator.defaultRunner} 改用
 * {@link ProcessOutputDrain.Tail} 后的语义回归 —— 「只取输出尾部」的对外契约不变。
 */
class TestsPassValidatorTailTest {

    private static String bigThenTailCommand() {
        return ShellRunner.isWindows()
                ? "('-' * 5000); 'TAIL-END'"
                : "head -c 5000 /dev/zero | tr '\\0' '-'; echo; echo TAIL-END";
    }

    private static String smallOutputCommand() {
        return ShellRunner.isWindows() ? "'echo-hello'" : "echo echo-hello";
    }

    @Test
    void largeOutputStillReturnsLastTail(@TempDir Path dir) throws Exception {
        TestsPassValidator.Runner.Result r = TestsPassValidator.defaultRunner()
                .run(bigThenTailCommand(), dir);
        assertEquals(0, r.exitCode(), "命令应正常结束: " + r.outputTail());
        assertTrue(r.outputTail().endsWith("TAIL-END"),
                "尾部语义必须保留最后 500 字符(含结尾标记): " + r.outputTail());
        assertTrue(r.outputTail().length() <= 501,
                "outputTail 必须封顶在 500 字符(加省略号): " + r.outputTail().length());
        assertTrue(r.outputTail().contains("-"), "长输出内容应保留: " + r.outputTail());
    }

    @Test
    void smallOutputIsUnchanged(@TempDir Path dir) throws Exception {
        TestsPassValidator.Runner.Result r = TestsPassValidator.defaultRunner()
                .run(smallOutputCommand(), dir);
        assertEquals(0, r.exitCode());
        assertEquals("echo-hello", r.outputTail(), "小输出不截断、原样返回");
    }
}