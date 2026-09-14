package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R505:ESC 取消运行中的 Bash —— waitFor 收到中断后级联杀树并返回可读取消结果。
 *
 * <p>此前 InterruptedException 直接上抛:上层按"被中断"整批丢弃,而
 * {@code killProcessTree} 永远执行不到,命令进程树继续在后台裸奔
 * (挂 30s 的命令会一直跑完才退场)。
 */
class BashInterruptTest {

    @TempDir
    Path dir;

    @Test
    void interruptDuringWaitForKillsTreeAndReturnsCancelResult() throws Exception {
        BashTool tool = new BashTool();
        ToolContext ctx = new ToolContext(dir, new FileStateCache());
        boolean windows = System.getProperty("os.name").toLowerCase().contains("win");
        // 两平台各取一条确定性的长命令(30s 量级,足够在 500ms 时打断)
        String longCmd = windows ? "ping -n 30 127.0.0.1" : "sleep 30";

        AtomicReference<ToolResult> outcome = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicBoolean workerInterruptedFlag = new AtomicBoolean(false);

        Thread worker = new Thread(() -> {
            try {
                var node = JsonNodeFactory.instance.objectNode();
                node.put("command", longCmd);
                node.put("timeout", 60_000L);
                outcome.set(tool.invoke(ctx, node));
                workerInterruptedFlag.set(Thread.currentThread().isInterrupted());
            } catch (Throwable t) {
                failure.set(t);
            }
        }, "bash-interrupt-test");

        long start = System.currentTimeMillis();
        worker.start();
        Thread.sleep(500); // 让子进程真正起来再打断
        worker.interrupt();
        worker.join(20_000);
        long elapsed = System.currentTimeMillis() - start;

        assertNull(failure.get(), "invoke 不应抛异常(取消路径内部消费中断): "
                + failure.get());
        assertFalse(worker.isAlive(), "worker 应在取消后很快返回,而不是等满 30s 命令");
        assertTrue(elapsed < 15_000, "应在打断后立即返回,实际耗时 " + elapsed + "ms");
        ToolResult r = outcome.get();
        assertTrue(r != null && r.content().contains("[已取消]"),
                "应返回可读取消结果: " + (r == null ? "null" : r.content()));
        assertFalse(workerInterruptedFlag.get(),
                "中断标记应在取消路径被消费,不污染后续轮次");
    }
}
