package dev.jclaudecode.cli;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * git 上下文测试(notes/47):gitContext 返回 Git: branch=xxx dirty=xxx;
 * 非 git 目录返回空串;git 环境不可用时跳过(仅"不可用",不含"结果不对"——见 gitRepoReturnsBranchInfo)。
 */
class CliGitContextTest {

    @TempDir
    Path tmpDir;

    /**
     * 临时 git 仓库 → 应返回 Git: branch=... dirty=... 。
     *
     * <p>跳过判据只覆盖"环境不可用"(PATH 无 git / git 无法提交);一旦 git 环境完整,
     * 结果就必须正确 —— R523 教训:旧版此处用"结果不符预期就跳过",把 {@code runGit}
     * 里一个必然越界的数组分配(功能恒失效)当环境依赖吞了 500+ 提交。
     * 跳过可以豁免环境,不能豁免结果。
     */
    @Test
    void gitRepoReturnsBranchInfo() throws Exception {
        // 尝试 init + commit 一次;git 不可用(含无法启动)则跳过(Maven 进程 PATH 不一定含 git)
        int rc = run(tmpDir, "git", "init", "-b", "main");
        Assumptions.assumeTrue(rc == 0, "git init 失败,跳过(环境依赖)");
        run(tmpDir, "git", "add", "-A");
        int rcCommit = run(tmpDir, "git", "commit", "-m", "init", "--allow-empty");
        Assumptions.assumeTrue(rcCommit == 0, "git commit 失败(如缺 user.name/email),跳过(环境依赖)");

        String info = Cli.gitContext(tmpDir);
        assertTrue(info.contains("Git:"),
                "git 环境完整但 gitContext 未返回结果 —— 功能缺陷,不是环境差异: " + info);
        assertTrue(info.contains("branch=main"), "应包含 branch=main: " + info);
        assertTrue(info.contains("dirty="), "应包含 dirty 字段: " + info);
    }

    /** 空目录(非 git 仓库) → 返回空串,不抛 */
    @Test
    void nonGitDirectoryReturnsEmpty() {
        String info = Cli.gitContext(tmpDir.resolve("not-git"));
        assertFalse(info.contains("Git:"), "非 git 目录不应返回 Git 信息: " + info);
    }

    /** 执行外部命令并返回退出码;无法启动(如 PATH 无 git)或超时返回 -1。 */
    private static int run(Path dir, String... cmd) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(dir.toFile());
        pb.redirectErrorStream(true);
        Process p;
        try {
            p = pb.start();
        } catch (java.io.IOException e) {
            // 命令不存在(本机实测:PortableGit 升级后 Maven 进程 PATH 丢失 git,
            // CreateProcess error=2)。设计意图是"环境依赖则跳过",而 assumeTrue
            // 只看退出码 —— 不接住这里,测试就会以 ERROR 收场而不是 skip。
            return -1;
        }
        boolean ok = p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS);
        return ok ? p.exitValue() : -1;
    }
}
