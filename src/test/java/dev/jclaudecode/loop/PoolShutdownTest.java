package dev.jclaudecode.loop;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/**
 * 并行批线程池有界关闭测试(审查 #11,round 492)。
 *
 * <p><b>守的是什么</b>:取消一轮时,已提交的并行工具要能被<b>迅速丢掉</b>。
 * 此前并行批用 {@code try (ExecutorService pool = ...)},而 JDK 21 的
 * {@code ExecutorService.close()} 是"{@code shutdown()} + 循环
 * {@code awaitTermination(1 天)}",且首次 {@link InterruptedException} 会被它自己吞掉并继续等 ——
 * 结果是"用户按了取消,进程却毫无反应"。
 *
 * <p><b>怎么钉住"有界"而不让测试自己挂一天</b>:用
 * {@link org.junit.jupiter.api.Assertions#assertTimeoutPreemptively} 给关闭动作套 5 秒抢占式上限。
 * 修复生效 → 约 300ms 返回;退化成 {@code close()} 语义 → 5 秒即被判负
 * (变异验证因此可跑,而不会把测试进程拖住一天)。
 */
class PoolShutdownTest {

    /** 起一个"忽略中断的卡死任务",返回它的停止开关。 */
    private static AtomicBoolean startUninterruptibleTask(ExecutorService pool, CountDownLatch started)
            throws InterruptedException {
        AtomicBoolean stop = new AtomicBoolean(false);
        pool.submit(() -> {
            started.countDown();
            while (!stop.get()) {
                try {
                    Thread.sleep(20);
                } catch (InterruptedException ignored) {
                    // 故意忽略中断:模拟真实存在的"卡死工具"(不可中断的本地 IO / 无超时的子进程)
                }
            }
        });
        assertTrue(started.await(5, TimeUnit.SECONDS), "任务应已启动");
        return stop;
    }

    /** 卡死的工具不得把关闭动作拖住 —— 这正是"Ctrl+C 救不回来"的根因。 */
    @Test
    void hungToolDoesNotBlockShutdown() throws Exception {
        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        CountDownLatch started = new CountDownLatch(1);
        AtomicBoolean stop = startUninterruptibleTask(pool, started);
        try {
            // 若退化成 ExecutorService.close() 的语义,这里会被 5 秒抢占式上限判负
            assertTimeoutPreemptively(Duration.ofSeconds(5),
                    () -> AgentLoop.shutdownBounded(pool, 300),
                    "关闭必须是有界的:卡死工具不能把调用方拖到一天量级");
        } finally {
            stop.set(true);
        }
    }

    /** 正常路径:任务已完成时关闭应立即返回,且池确实进入 shutdown。 */
    @Test
    void completedBatchShutsDownPromptly() throws Exception {
        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        assertEquals("ok", pool.submit(() -> "ok").get(5, TimeUnit.SECONDS));

        long t0 = System.nanoTime();
        AgentLoop.shutdownBounded(pool, 3_000);
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000;

        assertTrue(elapsedMs < 2_000, "任务已完成时不应等满上限,实际 " + elapsedMs + "ms");
        assertTrue(pool.isShutdown(), "关闭后池应处于 shutdown 状态");
    }

    /**
     * 中断语义:等待期间被中断时<b>不抛异常</b>且<b>中断标记被恢复</b>。
     *
     * <p>该方法在 {@code finally} 里被调用,抛出会覆盖掉真正的业务异常
     * (取消路径的 {@link InterruptedException});但标记必须补回去,
     * 否则上层"该不该停下来"的判断会丢信号(与审查 §2.14 同一条纪律)。
     */
    @Test
    void interruptionDuringWaitIsRestoredNotThrown() throws Exception {
        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        CountDownLatch started = new CountDownLatch(1);
        AtomicBoolean stop = startUninterruptibleTask(pool, started);
        try {
            Thread.currentThread().interrupt(); // 预置中断位:awaitTermination 会立刻抛出
            AgentLoop.shutdownBounded(pool, 5_000); // 不得抛出

            assertTrue(Thread.interrupted(), "中断标记必须被恢复,不能被静默吞掉");
        } finally {
            stop.set(true);
            Thread.interrupted(); // 清掉标记,避免污染同 JVM 内的其它测试
        }
    }
}
