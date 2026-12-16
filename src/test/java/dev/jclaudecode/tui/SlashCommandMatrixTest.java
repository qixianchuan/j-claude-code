package dev.jclaudecode.tui;

import dev.jclaudecode.TestProvider;
import dev.jclaudecode.cli.Cli;
import dev.jclaudecode.cli.SlashCommands;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.ToolRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TUI 斜杠命令逐命令冒烟矩阵(第 20 批,11-01 分期复审 §5.5 遗留的"逐命令不崩进程"测试)。
 *
 * <p>此前只有 {@link SlashCommandParityTest} 从源码抽命令名集合,不驱动任何 handler;
 * 单条命令在首任务前(loop 为 null)或默认配置下抛未检查异常会直接崩掉整个 TUI 事件循环,
 * 但既有测试覆盖不到。本类通过 {@link Fullscreen#slashCommand(String)}(包内可见 seam)
 * 对 {@link SlashCommands#ALL} 的每个主名与别名逐一驱动,断言:
 * <ul>
 *   <li>返回 {@code true}(命令被消费,不会落回模型对话);</li>
 *   <li>不抛异常,且 notice 不以「未知命令」开头(不是掉进兜底);</li>
 *   <li>{@code /exit} 与别名 {@code /quit} 把 running 置 false,其余命令不误退出。</li>
 * </ul>
 *
 * <p>环境隔离:每条命令用独立临时 cwd + 独立 {@link Fullscreen} 实例;`/models` 带参走
 * `/model` 同链路(避免无参后台线程真的出网);`/doctor` 只用静态形态(不跑 `net` 出网探针)。
 */
class SlashCommandMatrixTest {

    /** 需要带安全参数才能不触网/不后台长驻的命令;其余直接裸命令驱动。 */
    private static final Map<String, String> SAFE_INVOCATION = Map.of(
            "/models", "/models fake-model"
    );

    @TempDir
    Path dir;

    @AfterEach
    void restoreProviderFactory() {
        Cli.providerFactoryForTest(null);
    }

    @Test
    void everySpecSlashCommandIsConsumedWithoutCrashing() throws Exception {
        Cli.providerFactoryForTest(name -> new TestProvider(false));
        for (SlashCommands.Entry entry : SlashCommands.ALL) {
            for (String name : entry.allNames()) {
                Path cmdDir = Files.createTempDirectory(dir, "tui-cmd-");
                Session session = Session.create(cmdDir);
                try (Fullscreen app = Fullscreen.forTest(new TestProvider(false),
                        new ToolRegistry(), PermissionGate.defaults(), session, cmdDir, false, null)) {
                    String invocation = SAFE_INVOCATION.getOrDefault(name, name);
                    boolean handled = app.slashCommand(invocation);
                    assertTrue(handled, "TUI 斜杠命令未被命令表消费: " + invocation);
                    String notice = app.stateForTest().notice;
                    assertTrue(notice == null || !notice.startsWith("未知命令"),
                            "已登记命令不得落入未知命令兜底: " + invocation + " → " + notice);
                    boolean isExit = name.equals("/exit") || name.equals("/quit");
                    assertEquals(!isExit, app.runningForTest(),
                            "只有 /exit 与 /quit 应结束 running 标志: " + invocation);
                }
            }
        }
    }

    @Test
    void malformedArgumentsDoNotCrashTuiOrFallIntoUnknownFallback() throws Exception {
        Cli.providerFactoryForTest(name -> new TestProvider(false));
        List<String> invocations = List.of(
                "/goal", "/goal status",
                "/rewind abc", "/rewind 0",
                "/restore abc", "/restore 999",
                "/tasks kill", "/tasks kill abc",
                "/mode bogus", "/theme bogus", "/doctor bogus",
                "/compact hint",
                "/diff", "/diff foo.txt",
                "/trust-hooks confirm", "/trust-mcp confirm",
                "/effort high",
                "/export", "/sessions", "/sessions find x",
                "/cleanup bogus", "/audit 5",
                "/plan", "/plan",
                "/todo", "/usage", "/mcp", "/history", "/status", "/help", "/model");
        Path cmdDir = Files.createTempDirectory(dir, "tui-malformed-");
        try (Fullscreen app = Fullscreen.forTest(new TestProvider(false),
                new ToolRegistry(), PermissionGate.defaults(), Session.create(cmdDir),
                cmdDir, false, null)) {
            for (String invocation : invocations) {
                boolean handled = app.slashCommand(invocation);
                assertTrue(handled, "带参/畸形参数也应被消费而非落入模型: " + invocation);
                String notice = app.stateForTest().notice;
                assertTrue(notice == null || !notice.startsWith("未知命令"),
                        "已登记命令的畸形参数不得报未知命令: " + invocation + " → " + notice);
            }
            assertFalse(app.stateForTest().busy, "控制命令不应把 TUI 留在 busy 态");
        }
    }
}