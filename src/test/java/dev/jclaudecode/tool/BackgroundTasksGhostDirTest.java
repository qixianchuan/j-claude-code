package dev.jclaudecode.tool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 后台任务目录的序号与残留行为(审查批次 5)。
 *
 * <p>被修的缺陷:{@code start()} 先在类锁内 {@code createDirectories(NNNN)} 占位、
 * 分配序号,再在锁外拉进程。进程没起来时占位目录没人回收 —— 它没有 {@code meta.json},
 * 于是被 {@code list()} 静默跳过;{@code prune()} 只删超出 {@link BackgroundTasks#MAX_KEEP}
 * 的目录,加上 {@code nextSeq()} 取 max+1,这个序号就被永久占掉。修法是在
 * {@code processStarted == false} 时删掉占位目录。
 *
 * <p><b>为什么没有"进程起不来"的用例</b>:原先想用"不存在的可执行文件名"触发
 * {@code ProcessBuilder.start()} 抛 IOException,实测<b>行不通</b> ——
 * {@code ShellRunner.newProcess} 会把命令包进平台 shell({@code cmd /c ...}),
 * shell 自己能正常起来,只是内部报"命令未找到"并以非 0 退出,于是 start() 成功、
 * 甚至真的建了 output.log。要真正覆盖失败路径,得给 ShellRunner 加一个可注入
 * 失败/成功的接缝(类似 R474 的 setAuditFileForTest),属独立改动,本次未做。
 *
 * <p>因此这里改为断言**可观测的不变量**:一次成功启动恰好产生一个任务目录、
 * 序号单调递增、不留多余目录。这三条同时也是幽灵目录问题的反向护栏 ——
 * 若哪天序号分配又被破坏,本例会先红。
 */
class BackgroundTasksGhostDirTest {

    private static List<Path> taskDirs(Path root) throws IOException {
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        try (Stream<Path> s = Files.list(root)) {
            return s.filter(Files::isDirectory).sorted().toList();
        }
    }

    @Test
    void oneSuccessfulStartCreatesExactlyOneTaskDir(@TempDir Path cwd) throws Exception {
        BackgroundTasks tasks = new BackgroundTasks(cwd);
        Path root = cwd.resolve(".jclaudecode").resolve("tasks");

        String result = tasks.start("echo jcc-ghost-check");

        assertTrue(result.contains("#1"), "首个任务应为 #1,实际:" + result);
        List<Path> dirs = taskDirs(root);
        assertEquals(1, dirs.size(), "一次成功启动只应产生一个任务目录,实际:" + dirs);
        assertTrue(Files.isRegularFile(dirs.get(0).resolve("meta.json")),
                "任务目录应含 meta.json,否则 list() 会静默跳过它");
        assertTrue(awaitLogHandlesReleased(root), "进程退出后应释放日志句柄(否则临时目录清理失败)");
    }

    @Test
    void sequenceNumbersAreSequentialWithoutGaps(@TempDir Path cwd) throws Exception {
        BackgroundTasks tasks = new BackgroundTasks(cwd);

        for (int i = 1; i <= 3; i++) {
            String r = tasks.start("echo seq-" + i);
            assertTrue(r.contains("#" + i),
                    "序号应连续无空洞 —— 出现空洞说明有目录被创建又没被登记(幽灵目录),实际:" + r);
        }
        assertTrue(awaitLogHandlesReleased(cwd.resolve(".jclaudecode").resolve("tasks")),
                "进程退出后应释放日志句柄(否则临时目录清理失败)");
    }

    @Test
    void listShowsEveryStartedTask(@TempDir Path cwd) throws Exception {
        BackgroundTasks tasks = new BackgroundTasks(cwd);

        tasks.start("echo listed-1");
        tasks.start("echo listed-2");

        String listed = tasks.list();
        assertTrue(listed.contains("listed-1") && listed.contains("listed-2"),
                "/tasks 应列出两个任务,实际:" + listed);
        assertTrue(awaitLogHandlesReleased(cwd.resolve(".jclaudecode").resolve("tasks")),
                "进程退出后应释放日志句柄(否则临时目录清理失败)");
    }

    /**
     * 轮询到 output.log 全部可删为止(与 {@code BackgroundTasksKillTest} 同方法、
     * 同理由):Windows 上进程退出后句柄释放有短暂延迟,不等待则 {@code @TempDir}
     * 清理会失败 —— 那正是该测试里"实测教训"注释记录的问题。
     */
    private static boolean awaitLogHandlesReleased(Path tasksRoot) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline) {
            boolean allFree = true;
            if (Files.isDirectory(tasksRoot)) {
                try (Stream<Path> stream = Files.walk(tasksRoot)) {
                    for (Path logFile : stream
                            .filter(f -> f.getFileName().toString().equals("output.log")).toList()) {
                        try {
                            Files.delete(logFile);
                        } catch (Exception stillLocked) {
                            allFree = false;
                            break;
                        }
                    }
                } catch (Exception ignored) {
                    allFree = false;
                }
            }
            if (allFree) {
                return true;
            }
            Thread.sleep(100);
        }
        return false;
    }
}
