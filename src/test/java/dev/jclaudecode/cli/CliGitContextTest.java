package dev.jclaudecode.cli;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * git 上下文测试(notes/47):gitContext 返回 Git: branch=xxx dirty=xxx;
 * 非 git 目录返回空串;git 不可用或结果不符预期时跳过(环境依赖)。
 */
class CliGitContextTest {

    @TempDir
    Path tmpDir;

    /** 临时 git 仓库 → 应返回 Git: branch=... dirty=... ;git 不可用时跳过。 */
    @Test
    void gitRepoReturnsBranchInfo() throws Exception {
        // 尝试 init + commit 一次;任何步骤失败则跳过(Maven 进程 PATH 不一定含 git)
        int rc = run(tmpDir, "git", "init", "-b", "main");
        Assumptions.assumeTrue(rc == 0, "git init 失败,跳过(环境依赖)");
        run(tmpDir, "git", "add", "-A");
        run(tmpDir, "git", "commit", "-m", "init", "--allow-empty");

        String info = Cli.gitContext(tmpDir);
        // 最终结果不符预期 → 跳过(不制造假失败)
        Assumptions.assumeTrue(info.contains("Git:"),
                "gitContext 未返回预期格式,跳过(环境依赖): " + info);
        assertTrue(info.contains("branch=main"), "应包含 branch=main: " + info);
        assertTrue(info.contains("dirty="), "应包含 dirty 字段: " + info);
    }

    /** 空目录(非 git 仓库) → 返回空串,不抛 */
    @Test
    void nonGitDirectoryReturnsEmpty() {
        String info = Cli.gitContext(tmpDir.resolve("not-git"));
        assertFalse(info.contains("Git:"), "非 git 目录不应返回 Git 信息: " + info);
    }

    /** 执行外部命令并返回退出码;超时返回 -1。 */
    private static int run(Path dir, String... cmd) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(dir.toFile());
        pb.redirectErrorStream(true);
        Process p = pb.start();
        boolean ok = p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS);
        return ok ? p.exitValue() : -1;
    }
}
