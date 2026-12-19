package dev.jclaudecode.cli;

import dev.jclaudecode.llm.ChatProvider;
import dev.jclaudecode.loop.AgentLoop;
import dev.jclaudecode.loop.ToolObserver;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.Hooks;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.ToolRegistry;

import java.io.IOException;
import java.nio.file.Path;

/**
 * `jcc --serve` 装配与生命周期（§2.8 拆分：从 {@link Cli} 抽出）。
 *
 * <p>一个 serve 进程只有一个 {@link AgentLoop} / 一个 session / 一个会话级 Hooks；
 * HTTP 层由 {@link HeadlessHttpServer} 负责鉴权与串行执行。
 */
final class ServeMode {

    private ServeMode() {
    }

    /** 启动 HTTP SSE 服务并长驻，返回进程退出码（0=正常退出，2=配置/启动拒绝，1=启动失败，130=中断）。 */
    static int run(ChatProvider provider, ToolRegistry tools, PermissionGate gate, Session session,
        Path cwd, boolean bypass, String systemPrompt, Hooks sessionHooks) {
        // 无头 HTTP SSE 服务(notes/329,轮9):同 headless 内核,零依赖 JDK httpserver;
        // token 必须来自 JCC_HTTP_TOKEN(未配置则 start 拒绝——不提供无鉴权模式)
        // 批次 7 §2.13:一个 serve 进程只有一个 newLoop / 一个 session / 一个 sessionHooks,
        // 所有 /run 请求都是同一会话里的一次 runOnce(见 HeadlessHttpServer 的 executor
        // 复用同一 serveLoop 且 execLock 串行),故 SessionStart 整进程恰好一次是正确边界。
        AgentLoop serveLoop = Cli.newLoop(provider, tools, gate, Cli.approverFor(bypass, null),
                session, cwd, ToolObserver.noop(), systemPrompt, sessionHooks);
        HeadlessHttpServer server = new HeadlessHttpServer(
                System.getenv("JCC_HTTP_TOKEN"),
                (prompt, onDelta) -> serveLoop.runOnce(prompt,
                        // AgentLoop 的 delta 回调是 Consumer(不抛受检异常);
                        // SSE 写流失败属传输层故障,包 UncheckedIOException 上抛由执行路径收尾
                        text -> {
                            if (text != null && !text.isEmpty()) {
                                try {
                                    onDelta.accept(text);
                                } catch (IOException e) {
                                    throw new java.io.UncheckedIOException(e);
                                }
                            }
                        }).finalText());
        Thread shutdownHook = new Thread(() -> {
            if (!server.stopGracefully(Cli.SERVE_SHUTDOWN_GRACE_MS)) {
                System.err.println("[警告] HTTP 服务关闭宽限期已到(" + Cli.SERVE_SHUTDOWN_GRACE_MS
                        + "ms),仍有在途请求未完成,已强制停止");
            }
        }, "jcc-serve-shutdown");
        try {
            int port = server.start(0);
            Runtime.getRuntime().addShutdownHook(shutdownHook);
            System.err.println("HTTP SSE 服务已启动: http://127.0.0.1:" + port
                    + " (/run POST {\"prompt\":...}, Authorization: Bearer <JCC_HTTP_TOKEN>; /health 探活)");
            Thread.currentThread().join(); // 服务长驻:主线程挂起,进程由 kill/SIGINT 结束
            return 0;
        } catch (IllegalStateException e) {
            System.err.println(e.getMessage());
            return 2;
        } catch (IOException e) {
            System.err.println("HTTP 服务启动失败: " + e.getMessage());
            return 1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return 130;
        } finally {
            try {
                Runtime.getRuntime().removeShutdownHook(shutdownHook);
            } catch (IllegalStateException ignored) {
                // JVM 已在停机流程中：hook 正在/已经执行，无需移除
            }
            server.stop();
        }
    }
}
