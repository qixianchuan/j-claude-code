package dev.jclaudecode.tool;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;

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
}
