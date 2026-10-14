package dev.jclaudecode.tool;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** PathSafety 越界判定测试(FR-22 / notes/13 D6)。 */
class PathSafetyTest {

    @TempDir
    Path dir;

    /**
     * cwd 内指向 cwd 外的符号链接必须被拒绝:词法 normalize 不解析链接,
     * 单纯 startsWith 会被 {@code link -> ../x} 绕过(审查 round 28 修复)。
     * 无符号链接权限的环境(未开开发者模式的 Windows)直接跳过。
     */
    @Test
    void symlinkInsideCwdIsRejected() throws Exception {
        Path target = dir.getParent().resolve("symlink-target-" + System.nanoTime() + ".txt");
        Path link = dir.resolve("link.txt");
        try {
            Files.writeString(target, "outside");
            try {
                Files.createSymbolicLink(link, target);
            } catch (UnsupportedOperationException | FileSystemException e) {
                Assumptions.abort("当前环境不支持创建符号链接,跳过: " + e);
            }
            // 环境自检:链接必须真的可用(Windows 未开开发者模式时 createSymbolicLink 会
            // 返回成功但链接不可用),否则本用例在此环境没有意义 → 跳过而非失败
            if (!Files.isSymbolicLink(link)) {
                Assumptions.abort("符号链接创建后不可用(无权限/未开开发者模式),跳过");
            }
            Path resolved = link.toRealPath();
            Assumptions.assumeFalse(resolved.startsWith(dir.toRealPath()), "链接未指向 cwd 外,跳过");

            assertFalse(PathSafety.isInside(dir, link), "指向 cwd 外的符号链接不应视为 cwd 内");
            assertThrows(ToolException.class, () -> PathSafety.resolveInside(dir, "link.txt"));
        } finally {
            Files.deleteIfExists(link);
            Files.deleteIfExists(target);
        }
    }

    /** 空/空白路径 → ToolException,而不是把 cwd 自身当目标写入。 */
    @Test
    void resolveRejectsBlankPath() {
        assertThrows(ToolException.class, () -> PathSafety.resolve(dir, null));
        assertThrows(ToolException.class, () -> PathSafety.resolve(dir, ""));
        assertThrows(ToolException.class, () -> PathSafety.resolve(dir, "   "));
    }

    @Test
    void parentTraversalIsRejected() {
        assertThrows(ToolException.class, () -> PathSafety.resolveInside(dir, "../outside.txt"));
    }

    /**
     * 同前缀的兄弟目录不算 cwd 内。
     * {@code Path#startsWith} 按路径分段比较,{@code /x/proj2} 不以 {@code /x/proj} 开头,
     * 这里守住"字符串前缀比较"这种错误实现。
     */
    @Test
    void siblingDirectoryWithSamePrefixIsRejected() throws Exception {
        Path cwd = dir.resolve("proj");
        Path sibling = dir.resolve("proj2");
        Files.createDirectories(cwd);
        Files.createDirectories(sibling);

        assertFalse(PathSafety.isInside(cwd, sibling), "proj2 不应被视为 proj 内");
        assertFalse(PathSafety.isInside(cwd, sibling.resolve("a.txt")));
        assertTrue(PathSafety.isInside(cwd, cwd.resolve("a.txt")), "cwd 内路径应放行");
    }

    /**
     * 原子写的临时文件名必须每次不同(R523,审查挂账)。
     *
     * <p>固定 {@code <目标>.tmp} 时,两个进程并发编辑同一文件会共用同一条 tmp 路径:
     * 后写者覆盖前者的内容,或前者的 move 把后者的 tmp 移走让后者撞 NoSuchFile。
     * 这里钉住"两次调用给出不同路径"这一可确定性验证的不变量 —— 真正的跨进程竞态
     * 无法在单测里稳定复现(时序相关),但不变量本身可以。
     */
    @Test
    void uniqueTempSiblingDiffersPerCall() {
        Path target = dir.resolve("pom.xml");
        Path a = PathSafety.uniqueTempSibling(target);
        Path b = PathSafety.uniqueTempSibling(target);

        assertFalse(a.equals(b), "同一目标的两次调用必须给出不同临时路径");
        assertFalse(a.toString().contentEquals(b.toString()));
        // nanoTime 单调:连打两次也不该撞(同一进程内不会重现)
        assertEquals(2L, java.util.stream.Stream.of(a, b).distinct().count(),
                "两次调用应给出两个不同路径");
    }

    /**
     * 临时文件必须与目标同目录:ATOMIC_MOVE 跨卷会退化成"复制 + 删",失去原子性。
     * 同时保留目标名作前缀(残留文件可追溯到是哪个目标),并以 .tmp 结尾(与既有约定一致)。
     */
    @Test
    void uniqueTempSiblingStaysInSameDirectory() {
        Path target = dir.resolve("src").resolve("Main.java");
        Path tmp = PathSafety.uniqueTempSibling(target);

        assertEquals(target.getParent(), tmp.getParent(),
                "临时文件必须与目标同目录,否则 ATOMIC_MOVE 跨卷会失去原子性");
        assertTrue(tmp.getFileName().toString().startsWith("Main.java."),
                "临时名应保留目标文件名作前缀,便于残留时追溯");
        assertTrue(tmp.getFileName().toString().endsWith(".tmp"), "临时名应以 .tmp 结尾");
        assertFalse(Files.exists(tmp), "本方法只算路径,不应创建文件(写入由调用方负责)");
    }
}
