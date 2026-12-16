package dev.jclaudecode.mcp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 18 批（OPEN-ITEMS §1.1 8.4 / §3.3 决策②）：{@link StdioTransport#close()} 必须有界返回。
 *
 * <p>旧实现末尾直接 {@code reader.close()}：Windows 上父进程先死、孙进程 reparent 后仍持有
 * stdout 管道写端时，读线程卡在 ReadFile 持有 BufferedReader 内部锁，close() 抢锁无限等待
 * （批次 3A 实测 4508ms+）。本测试两层确定性验证：
 * <ol>
 *   <li>假阻塞 reader 直接测 {@code closeReaderBounded} 的超时语义（毫秒级）；</li>
 *   <li>真实 Windows 孤儿孙进程拓扑：{@link OrphanGrandchildLauncher} → {@link Intermediate}
 *       两跳后退出，最后一级静默子进程继承着 stdout 管道写端存活；此时 launcher 与中继都已死，
 *       {@code process.descendants()} 再也看不到孙进程（批次 3A 实测的 1/10 逃逸形态），
 *       调用 {@code StdioTransport.close()} 断言在 5s 内返回（旧实现要等孙进程 ~12s 结束）。</li>
 * </ol>
 */
class StdioTransportCloseBoundedTest {

    @Test
    void closeReaderBoundedAbandonsBlockingCloseWithinDeadline() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        BufferedReader stuck = new BufferedReader(new StringReader("")) {
            @Override
            public void close() throws IOException {
                entered.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        long start = System.nanoTime();
        boolean done;
        try {
            done = StdioTransport.closeReaderBounded(stuck, 200);
        } finally {
            release.countDown();
        }
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertFalse(done, "close 阻塞时必须超时放弃等待（旧实现直接 reader.close() 无限挂起）");
        assertTrue(elapsedMs < 2_000, "必须在有界时间内返回，实际 " + elapsedMs + "ms");
        assertTrue(entered.await(1, TimeUnit.SECONDS), "关闭动作应已在后台虚拟线程里启动");
    }

    @Test
    void closeReaderBoundedCompletesAndPropagatesFailure() throws Exception {
        assertTrue(StdioTransport.closeReaderBounded(
                new BufferedReader(new StringReader("x")), 1_000), "正常 reader 应按时关闭并返回 true");

        BufferedReader failing = new BufferedReader(new StringReader("x")) {
            @Override
            public void close() throws IOException {
                throw new IOException("close boom");
            }
        };
        IOException err = assertThrows(IOException.class,
                () -> StdioTransport.closeReaderBounded(failing, 1_000));
        assertTrue(err.getMessage().contains("close boom"), "异常消息不符: " + err.getMessage());

        CountDownLatch never = new CountDownLatch(1);
        BufferedReader stuck = new BufferedReader(new StringReader("")) {
            @Override
            public void close() throws IOException {
                try {
                    never.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        try {
            assertFalse(StdioTransport.closeReaderBounded(stuck, 0),
                    "timeoutMs<=0 视为不等，应立即放弃");
        } finally {
            never.countDown();
        }
    }

    @Test
    void closeReturnsBoundedWhenOrphanGrandchildHoldsStdoutPipe(@TempDir Path dir) throws Exception {
        Path launcherPidFile = dir.resolve("launcher.pid");
        Path grandchildPidFile = dir.resolve("grandchild.pid");
        String javaBin = Path.of(System.getProperty("java.home"), "bin",
                isWindows() ? "java.exe" : "java").toString();
        String cp = Path.of(OrphanGrandchildLauncher.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI()).toString();
        List<String> cmd = List.of(javaBin, "-cp", cp, OrphanGrandchildLauncher.class.getName(),
                launcherPidFile.toString(), grandchildPidFile.toString(), "12");
        StdioTransport transport = new StdioTransport(cmd);
        // 模拟真实调用方：持续等响应（会阻塞在 reader.readLine 并持有 BufferedReader 锁）
        Thread caller = Thread.ofVirtual().start(() -> {
            try {
                while (true) {
                    transport.receiveLine();
                }
            } catch (Exception ignored) {
            }
        });
        long grandchildPid = -1;
        try {
            long launcherPid = Long.parseLong(waitForPid(launcherPidFile));
            long waitFiles = System.currentTimeMillis() + 8_000;
            while (!Files.exists(grandchildPidFile) && System.currentTimeMillis() < waitFiles) {
                Thread.sleep(50);
            }
            assertTrue(Files.exists(grandchildPidFile), "中继进程应已写出孙进程 pid");
            grandchildPid = Long.parseLong(Files.readString(grandchildPidFile, StandardCharsets.UTF_8).trim());
            // 等两跳中继全部退出（父先死、孙 reparent 持管），只剩孙进程存活
            long finalLauncher = launcherPid;
            long waitExit = System.currentTimeMillis() + 6_000;
            while (System.currentTimeMillis() < waitExit
                    && ProcessHandle.of(finalLauncher).map(ProcessHandle::isAlive).orElse(false)) {
                Thread.sleep(50);
            }
            assertFalse(ProcessHandle.of(finalLauncher).map(ProcessHandle::isAlive).orElse(false),
                    "launcher 应已先退出");
            assertTrue(ProcessHandle.of(grandchildPid).map(ProcessHandle::isAlive).orElse(false),
                    "孙进程应仍存活并持有 stdout 管道");
            Thread.sleep(200);
            assertTrue(caller.isAlive(),
                    "调用方应仍阻塞在 receiveLine（stdout 管道写端仍被孙进程持有）");

            long start = System.nanoTime();
            transport.close();
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertTrue(elapsedMs < 5_000,
                    "close() 必须在孤儿孙进程持管拓扑下有界返回，实际 " + elapsedMs + "ms");
        } finally {
            if (grandchildPid > 0) {
                ProcessHandle.of(grandchildPid).ifPresent(ProcessHandle::destroyForcibly);
            }
            caller.interrupt();
        }
    }

    private static String waitForPid(Path pidFile) throws Exception {
        long deadline = System.currentTimeMillis() + 8_000;
        while (System.currentTimeMillis() < deadline) {
            if (Files.exists(pidFile)) {
                String s = Files.readString(pidFile, StandardCharsets.UTF_8).trim();
                if (!s.isEmpty()) {
                    return s;
                }
            }
            Thread.sleep(50);
        }
        throw new AssertionError("未等到 pid 文件: " + pidFile);
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    /**
     * 测试夹具（第一跳）：记录自身 pid，启动中继 {@link Intermediate}（继承 stdout/stderr/stdin）
     * 并等它退出，随后自身退出 —— 形成「launcher 已死、中继也已死、孙进程 reparent 仍持管道」。
     */
    public static final class OrphanGrandchildLauncher {
        public static void main(String[] args) throws Exception {
            Files.writeString(Path.of(args[0]), Long.toString(ProcessHandle.current().pid()),
                    StandardCharsets.UTF_8);
            String javaBin = Path.of(System.getProperty("java.home"), "bin",
                    isWindows() ? "java.exe" : "java").toString();
            String cp = Path.of(OrphanGrandchildLauncher.class.getProtectionDomain()
                    .getCodeSource().getLocation().toURI()).toString();
            Process relay = new ProcessBuilder(javaBin, "-cp", cp, Intermediate.class.getName(),
                    args[1], args[2])
                    .redirectOutput(ProcessBuilder.Redirect.INHERIT)
                    .redirectError(ProcessBuilder.Redirect.INHERIT)
                    .redirectInput(ProcessBuilder.Redirect.INHERIT)
                    .start();
            relay.waitFor(3, TimeUnit.SECONDS);
            System.exit(0);
        }
    }

    /**
     * 测试夹具（第二跳）：启动一个继承本进程 stdout/stderr/stdin 的静默长睡子进程，
     * 写出孙进程 pid 后立刻退出（孙进程的 ppid 指向本进程，而本进程随后从进程表消失）。
     */
    public static final class Intermediate {
        public static void main(String[] args) throws Exception {
            int seconds = Integer.parseInt(args[1]);
            ProcessBuilder pb;
            if (isWindows()) {
                pb = new ProcessBuilder("powershell", "-NoProfile", "-NonInteractive", "-Command",
                        "Start-Sleep -Seconds " + seconds);
            } else {
                pb = new ProcessBuilder("sleep", Integer.toString(seconds));
            }
            pb.redirectOutput(ProcessBuilder.Redirect.INHERIT);
            pb.redirectError(ProcessBuilder.Redirect.INHERIT);
            pb.redirectInput(ProcessBuilder.Redirect.INHERIT);
            Process child = pb.start();
            Files.writeString(Path.of(args[0]), Long.toString(child.pid()), StandardCharsets.UTF_8);
            System.exit(0);
        }
    }
}