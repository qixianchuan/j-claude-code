package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 后台 Bash 任务(notes/374,阶段十 G59):
 * background:true 立即返回任务号与日志路径、日志落盘、/tasks 清单、meta 记录 pid。
 * 命令用 echo(跨平台:PowerShell 与 sh 同语义)。
 */
class BackgroundBashTest {

    @TempDir
    Path dir;

    @Test
    void backgroundStartReturnsImmediatelyAndLogs() throws Exception {
        BashTool tool = new BashTool();
        var ctx = new ToolContext(dir);
        var input = JsonNodeFactory.instance.objectNode()
                .put("command", "echo bg-marker-374")
                .put("background", true);

        long t0 = System.nanoTime();
        ToolResult result = tool.invoke(ctx, input);
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000;

        assertTrue(elapsedMs < 15_000, "后台启动应立即返回,实测 " + elapsedMs + "ms");
        assertTrue(result.content().contains("已在后台启动任务 #"), result.content());
        assertTrue(result.content().contains("日志"), "必须告知日志路径");

        // 日志最终应出现命令输出(异步写,轮询等一段时间)
        Path log = dir.resolve(".jclaudecode").resolve("tasks").resolve("0001").resolve("output.log");
        assertTrue(waitFor(log, "bg-marker-374", 15_000), "日志应包含命令输出: " + log);
        // 进程退出前会短暂占住 redirect 目标文件;不等它释放,@TempDir 清理会失败
        // (notes/374 实测教训的确定性写法:以"文件可被删除"为句柄已释放的判据)
        assertTrue(awaitHandleRelease(log), "后台任务结束后应释放日志句柄: " + log);
    }

    @Test
    void listShowsTaskWithStatusAndLog() throws Exception {
        BashTool tool = new BashTool();
        tool.invoke(new ToolContext(dir), JsonNodeFactory.instance.objectNode()
                .put("command", "echo listed-task")
                .put("background", true));

        // 等命令跑完再断言:进程活着时 Windows 锁住日志文件,过早结束测试会让
        // @TempDir 清理失败(实测教训)。先等日志出现内容,再等句柄释放。
        Path log = dir.resolve(".jclaudecode").resolve("tasks").resolve("0001").resolve("output.log");
        assertTrue(waitFor(log, "listed-task", 15_000), "日志应包含命令输出: " + log);

        String listing = new BackgroundTasks(dir).list();
        assertTrue(listing.contains("后台任务"));
        assertTrue(listing.contains("echo listed-task"));
        assertTrue(listing.contains("[运行中]") || listing.contains("[已结束]"),
                "状态二选一: " + listing);
        assertTrue(listing.contains("output.log"));

        assertTrue(awaitHandleRelease(log), "后台任务结束后应释放日志句柄: " + log);
    }

    @Test
    void emptyListGivesHint() {
        String listing = new BackgroundTasks(dir).list();
        assertTrue(listing.contains("暂无后台任务"));
    }

    /**
     * 等日志句柄释放:Windows 下父子进程对 redirect 目标文件的占用不会瞬间消失,
     * 测试若不等待就结束,{@code @TempDir} 清理会报"Failed to delete"。
     * 判据取"文件能否被删除"——比固定 sleep 更确定,也顺带断言了
     * "后台任务不该长期占住日志句柄"这条性质。
     *
     * @return 15 秒内成功释放并删除日志返回 true
     */
    private static boolean awaitHandleRelease(Path log) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline) {
            try {
                Files.delete(log);
                return true;
            } catch (Exception stillLocked) {
                Thread.sleep(100);
            }
        }
        return false;
    }

    private static boolean waitFor(Path log, String needle, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (Files.exists(log)) {
                try {
                    if (Files.readString(log).contains(needle)) {
                        return true;
                    }
                } catch (Exception ignored) {
                    // 日志还在写,继续等
                }
            }
            Thread.sleep(100);
        }
        return false;
    }
}
