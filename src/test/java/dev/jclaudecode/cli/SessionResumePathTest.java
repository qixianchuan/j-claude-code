package dev.jclaudecode.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code --resume} 路径解析/展示的纯函数用例(第 22 批)。
 *
 * <p>端到端相对路径/非法字符见 {@link CliNonInteractiveRunTest};这里补齐跨平台可直接断言的
 * 规则:相对路径按 cwd 解析并规范化为绝对路径、非法字符转可读 {@link IOException}、
 * 同根尽量相对化、跨盘符/不同根退回绝对路径而不抛异常。
 */
class SessionResumePathTest {

    @TempDir
    Path dir;

    @Test
    void relativePathIsResolvedAgainstCwdAndNormalized() throws Exception {
        Path cwd = dir.resolve("proj").toAbsolutePath().normalize();

        Path resolved = Cli.resolveSessionTranscript("sub/../a/session.jsonl", cwd);

        assertTrue(resolved.isAbsolute(), "相对路径必须解析成绝对路径: " + resolved);
        assertEquals(cwd.resolve("a/session.jsonl").toAbsolutePath().normalize(), resolved);
    }

    @Test
    void plainJsonlFileNameIsAlsoResolvedAgainstCwd() throws Exception {
        Path cwd = dir.toAbsolutePath().normalize();

        Path resolved = Cli.resolveSessionTranscript("only-name.jsonl", cwd);

        assertEquals(cwd.resolve("only-name.jsonl"), resolved,
                "仅以 .jsonl 结尾(无分隔符)也走路径分支,应按 cwd 解析");
    }

    @Test
    void absolutePathIsKeptNormalized() throws Exception {
        Path cwd = dir.resolve("cwd").toAbsolutePath().normalize();
        Path file = dir.resolve("elsewhere").resolve("..").resolve("s.jsonl").toAbsolutePath().normalize();

        Path resolved = Cli.resolveSessionTranscript(file.toString(), cwd);

        assertEquals(file, resolved);
    }

    @Test
    void illegalPathCharacterBecomesReadableIOException() {
        IOException e = assertThrows(IOException.class,
                () -> Cli.resolveSessionTranscript("bad\u0000name.jsonl", dir));
        assertTrue(e.getMessage().contains("无效的会话路径"), "message=" + e.getMessage());
        assertTrue(e.getMessage().contains("bad\u0000name.jsonl") || e.getMessage().contains("bad"),
                "错误文案应带上原始入参便于定位: " + e.getMessage());
    }

    @Test
    void displayPathRelativizesWhenSameRoot() {
        Path cwd = dir.toAbsolutePath().normalize();
        Path file = cwd.resolve("logs").resolve("session.jsonl");

        String shown = Cli.displaySessionPath(cwd, file);

        assertEquals(cwd.relativize(file).toString(), shown);
        assertFalse(Path.of(shown).isAbsolute());
    }

    @Test
    void displayPathFallsBackToAbsoluteAcrossRootsWithoutThrowing() {
        File[] roots = File.listRoots();
        if (roots.length < 2) {
            // 单根文件系统(多数 Linux/macOS)无法构造不同 root;退回验证同根相对化本身可用
            Path cwd = dir.toAbsolutePath().normalize();
            Path file = cwd.resolve("s.jsonl");
            assertEquals(cwd.relativize(file).toString(), Cli.displaySessionPath(cwd, file));
            return;
        }
        Path cwd = roots[0].toPath().resolve("work").toAbsolutePath().normalize();
        Path file = roots[1].toPath().resolve("data").resolve("s.jsonl").toAbsolutePath().normalize();

        String shown = Cli.displaySessionPath(cwd, file);

        assertEquals(file.toString(), shown, "跨盘符无法相对化时应原样显示规范化绝对路径,而不是抛异常阻断恢复");
    }
}