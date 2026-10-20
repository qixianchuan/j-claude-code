package dev.jclaudecode.tool;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * R529:带锚定的递归删除回归。
 *
 * <p>背景:R521/notes/430 已证明 Windows junction 在 NOFOLLOW 语义下仍是目录,
 * {@code Files.walk} 会下钻。清理路径此前同样是 {@code walk → reverse → delete},
 * 若目录内(或目录本身)有指向区外的 junction,会先删掉目标目录里的真实文件,
 * 把"读越界"升级成"删越界"。
 */
class PathSafetyDeleteTest {

    /** junction 链接路径(测试自建;收尾先删链接本身,防止 @TempDir 清理穿过它)。 */
    private Path link;

    @AfterEach
    void removeLink() throws IOException {
        if (link != null) {
            Files.deleteIfExists(link);
        }
    }

    @Test
    void deletesNormalTree(@TempDir Path tmp) throws Exception {
        Path root = Files.createDirectories(tmp.resolve("asset"));
        Path task = Files.createDirectories(root.resolve("0001"));
        Files.createDirectories(task.resolve("sub"));
        Files.writeString(task.resolve("a.txt"), "a");
        Files.writeString(task.resolve("sub/b.txt"), "b");

        PathSafety.deleteRecursively(root, task);

        assertFalse(Files.exists(task), "普通目录树应被完整删除");
        assertTrue(Files.isDirectory(root), "根目录本身不应被删除");
    }

    /**
     * 目录<b>内部</b>的 junction:只删链接,不删它指向的区外内容。
     * 这是 BackgroundTasks/Checkpoints 自动清理最可能遇到的形态。
     */
    @Test
    @EnabledOnOs(OS.WINDOWS)
    void windowsJunctionInsideTreeDoesNotDeleteOutside(@TempDir Path tmp) throws Exception {
        Path root = Files.createDirectories(tmp.resolve("asset"));
        Path task = Files.createDirectories(root.resolve("0001"));
        Path vault = Files.createDirectories(tmp.resolve("vault"));
        Path secret = vault.resolve("secret.txt");
        Files.writeString(secret, "JUNCTION_DELETE_SECRET_7842");
        Files.writeString(task.resolve("normal.txt"), "normal");

        link = task.resolve("link");
        assumeTrue(mklink(link, vault), "mklink /J 不可用,跳过");
        assumeTrue(Files.isDirectory(link), "junction 建立失败");

        PathSafety.deleteRecursively(root, task);

        assertTrue(Files.exists(secret), "junction 指向的区外文件不得被删除");
        assertFalse(Files.exists(task), "任务目录本身(含 junction 链接)应被清理");
        link = null; // 已随任务目录删除
    }

    /**
     * 待删目录<b>本身</b>就是指向区外的 junction:必须拒绝,连链接也不动。
     * 调用方按"清理失败"处理(保留现场),而不是冒险穿透。
     */
    @Test
    @EnabledOnOs(OS.WINDOWS)
    void windowsJunctionAsTargetIsRefused(@TempDir Path tmp) throws Exception {
        Path root = Files.createDirectories(tmp.resolve("asset"));
        Path vault = Files.createDirectories(tmp.resolve("vault"));
        Path secret = vault.resolve("secret.txt");
        Files.writeString(secret, "JUNCTION_DELETE_SECRET_7842");

        link = root.resolve("0001");
        assumeTrue(mklink(link, vault), "mklink /J 不可用,跳过");

        IOException ex = assertThrows(IOException.class,
                () -> PathSafety.deleteRecursively(root, link));
        assertTrue(ex.getMessage().contains("越界"),
                "应明确报告越界拒绝,而不是静默穿透: " + ex.getMessage());
        assertTrue(Files.exists(secret), "被拒绝时区外内容必须原样保留");
    }

    /** POSIX 符号链接目录:walkFileTree 不跟随链接,只删链接本身。 */
    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void posixSymlinkDirDoesNotDeleteOutside(@TempDir Path tmp) throws Exception {
        Path root = Files.createDirectories(tmp.resolve("asset"));
        Path task = Files.createDirectories(root.resolve("0001"));
        Path vault = Files.createDirectories(tmp.resolve("vault"));
        Path secret = vault.resolve("secret.txt");
        Files.writeString(secret, "SYMLINK_DELETE_SECRET_7842");

        link = task.resolve("link");
        Files.createSymbolicLink(link, vault);

        PathSafety.deleteRecursively(root, task);

        assertTrue(Files.exists(secret), "符号链接指向的区外文件不得被删除");
        assertFalse(Files.exists(task), "任务目录本身(含符号链接)应被清理");
        link = null;
    }

    /** 建目录链接:Windows 走 junction(免特权)。 */
    private static boolean mklink(Path link, Path target) throws Exception {
        Process p = new ProcessBuilder("cmd.exe", "/c", "mklink", "/J",
                link.toAbsolutePath().toString(), target.toAbsolutePath().toString())
                .redirectErrorStream(true).inheritIO().start();
        return p.waitFor() == 0;
    }
}
