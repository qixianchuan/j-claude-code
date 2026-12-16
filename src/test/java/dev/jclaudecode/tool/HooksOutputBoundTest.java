package dev.jclaudecode.tool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Method;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 14 批（OPEN-ITEMS §2.23）：{@code Hooks.runShell} 的输出捕获必须有界且正常小输出逐字不变。
 *
 * <p>旧实现把 stdout/stderr 无上限追加进 {@link StringBuffer}（stdout 还会拼进用户输入），
 * 一个刷日志的 hook 就能打爆内存/prompt；本用例用真实 shell 吐 20 万字符，
 * 断言捕获被 30,000 字符上限封顶并带截断提示（旧实现返回 20 万字符、无提示 → 红）。
 * 上限/提示文案在此刻意写字面量（不引用生产常量），保证回退生产文件时本用例仍可编译并转红。
 */
class HooksOutputBoundTest {

    private static final int EXPECTED_MAX_OUTPUT_CHARS = 30_000;
    private static final String EXPECTED_TRUNCATED_NOTICE =
            "\n[hook 输出超过 " + EXPECTED_MAX_OUTPUT_CHARS + " 字符已截断]";

    /** 反射取 private static runShell（与 HooksCancelCleanupTest 同一测试手法，不侵入生产签名）。 */
    private static final Method RUN_SHELL = findRunShell();

    private static Method findRunShell() {
        try {
            Method m = Hooks.class.getDeclaredMethod("runShell",
                    String.class, String.class, Path.class, long.class);
            m.setAccessible(true);
            return m;
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("Hooks.runShell 签名应为 (String,String,Path,long)", e);
        }
    }

    private static String smallOutputCommand() {
        return ShellRunner.isWindows() ? "'hello-hook'" : "echo hello-hook";
    }

    private static String bigOutputCommand() {
        return ShellRunner.isWindows()
                ? "('x' * 200000)"
                : "head -c 200000 /dev/zero | tr '\\0' x";
    }

    private static Hooks.Result run(String command, Path dir) throws Exception {
        return (Hooks.Result) RUN_SHELL.invoke(null, command, "{}", dir, 60_000L);
    }

    @Test
    void smallOutputIsUnchangedWithoutTruncationNotice(@TempDir Path dir) throws Exception {
        Hooks.Result r = run(smallOutputCommand(), dir);
        assertEquals(0, r.exitCode(), "小输出命令应正常结束: " + r.stderr());
        assertTrue(r.stdout().strip().equals("hello-hook"),
                "正常小输出必须逐字不变: " + r.stdout());
        assertFalse(r.stdout().contains("已截断"), "未超限不应出现截断提示: " + r.stdout());
    }

    @Test
    void hugeStdoutIsBoundedAndMarkedTruncated(@TempDir Path dir) throws Exception {
        Hooks.Result r = run(bigOutputCommand(), dir);
        assertEquals(0, r.exitCode(), "大输出命令应正常结束: " + r.stderr());
        assertTrue(r.stdout().startsWith("xxxx"), "应保留输出头部: " + r.stdout().substring(0,
                Math.min(20, r.stdout().length())));
        assertTrue(r.stdout().length() <= EXPECTED_MAX_OUTPUT_CHARS + EXPECTED_TRUNCATED_NOTICE.length(),
                "stdout 捕获必须封顶在 30,000 字符内（旧实现返回 20 万字符）: "
                        + r.stdout().length());
        assertTrue(r.stdout().endsWith(EXPECTED_TRUNCATED_NOTICE),
                "超限时必须附截断提示: 末尾=" + r.stdout().substring(
                        Math.max(0, r.stdout().length() - 60)));
    }
}