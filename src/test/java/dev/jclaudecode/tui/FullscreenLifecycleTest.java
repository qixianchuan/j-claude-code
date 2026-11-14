package dev.jclaudecode.tui;

import dev.jclaudecode.TestProvider;
import dev.jclaudecode.loop.AgentLoop;
import dev.jclaudecode.loop.Approver;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.ToolRegistry;
import org.jline.terminal.Attributes;
import org.jline.terminal.Terminal;
import org.jline.terminal.impl.ExternalTerminal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TUI 终端进入/退出配对测试(P1-4)。
 *
 * <p><b>为什么这段必须单独测</b>:全仓唯一一处"把用户终端切到 raw 模式、切备用屏幕、隐藏光标"
 * 的地方。这些操作**不是进程内的状态**,而是终端设备的当前模式 —— 漏还原任何一样,用户退出后
 * 得到的是:按键不回显、Ctrl+C 失效、屏幕停在黑屏。此时连"再运行一次程序"都救不回来,
 * 只能 {@code reset}。而这段此前 0 覆盖:它内联在 {@code loop()} 的 {@code if (terminal == null)}
 * 分支里,而注入终端的测试刻意不进该分支。
 *
 * <p><b>用什么约束</b>
 * <ul>
 *   <li><b>顺序</b>:先关括号粘贴({@code \033[?2004l})、再退出备用屏幕、最后恢复光标 ——
 *       顺序错了会出现"已回到主屏幕但光标仍隐藏"之类的中间态;</li>
 *   <li><b>属性还原</b>:进入后 {@code ECHO}/{@code ICANON} 必须为 false(raw 生效),
 *       退出后必须回到 true —— 这是"终端不被搞坏"的唯一判据,比任何转义序列都硬;</li>
 *   <li><b>幂等与缺终端</b>:{@code close()} 会被 try-with-resources 调用,也可能在
 *       {@code loop()} 从未成功进入 TUI 模式时被调用(构造成功、runAll 抛异常),两条路径都不得二次伤害。</li>
 * </ul>
 *
 * <p><b>驱动方式</b>:注入 {@code xterm-256color} 的流式终端(JLine 的 {@code ExternalTerminal}),
 * 调 {@code enterTuiModeForTest()} 走**与生产同一个** {@code enterTuiMode},再调
 * {@code close()}。{@code dumb} 终端不会输出 {@code exit_ca_mode}/{@code cursor_visible}
 * 这两个能力,故不能拿它做断言。
 */
class FullscreenLifecycleTest {

    /** 关括号粘贴(R459 开启的 {@code \033[?2004h} 的逆操作)。 */
    private static final String BRACKETED_PASTE_OFF = "\u001B[?2004l";
    /** xterm 退出备用屏幕。 */
    private static final String EXIT_CA_MODE = "\u001B[?1049l";
    /** xterm 恢复光标显示({@code \033[?12;25h} 的逆操作是 {@code cursor_invisible} 的 {@code \033[?25l})。 */
    private static final String CURSOR_VISIBLE = "\u001B[?12;25h";

    @TempDir
    Path dir;

    /** 捕获终端输出;用 UTF-8 解码,转义序列是纯 ASCII 不受影响。 */
    private ByteArrayOutputStream out;

    private Terminal terminal;
    private Fullscreen app;

    /** 建一个"已进入 TUI 模式"的实例:注入终端 + 走生产同一份 enterTuiMode。 */
    private void enterTuiMode() throws Exception {
        out = new ByteArrayOutputStream();
        // 直接构造 ExternalTerminal,不走 TerminalBuilder —— 后者在 surefire fork 里做系统
        // 探测要 20~40 秒(独立 JVM 里只要 0.2 秒),一个用例就把测试拖成分钟级
        terminal = new ExternalTerminal("fullscreen-lifecycle-test", "xterm-256color",
                new ByteArrayInputStream(new byte[0]), out, StandardCharsets.UTF_8);
        app = Fullscreen.forTest(new TestProvider(false), new ToolRegistry(),
                PermissionGate.defaults(), Session.create(dir), dir, false, terminal);
        app.enterTuiModeForTest();

    }

    /** 已进入 TUI 模式时 raw mode 必须生效(否则整个按键即时响应都不成立)。 */
    private boolean echoEnabled() {
        return terminal.getAttributes().getLocalFlag(Attributes.LocalFlag.ECHO);
    }

    @Test
    void closeEmitsRestoreSequenceInOrder() throws Exception {
        enterTuiMode();
        out.reset(); // 丢掉进入序列,只看退出

        app.close();

        String written = out.toString(StandardCharsets.UTF_8);
        int paste = written.indexOf(BRACKETED_PASTE_OFF);
        int caMode = written.indexOf(EXIT_CA_MODE);
        int cursor = written.indexOf(CURSOR_VISIBLE);

        assertTrue(paste >= 0, "退出必须关闭括号粘贴模式,否则粘贴仍被 ESC[200~ 包裹。实际输出: "
                + escape(written));
        assertTrue(caMode >= 0, "退出必须回到主屏幕,否则用户停在黑屏。实际输出: " + escape(written));
        assertTrue(cursor >= 0, "退出必须恢复光标,否则用户看不到光标。实际输出: " + escape(written));
        assertTrue(paste < caMode, "顺序:先关括号粘贴再退出备用屏幕");
        assertTrue(caMode < cursor, "顺序:退出备用屏幕后恢复光标");
    }

    /**
     * 属性还原:这条比转义序列更硬 —— 序列发错了顶多显示异常,属性没还原是**终端不可用**。
     *
     * <p>{@code ECHO}/{@code ICANON} 在 raw 模式下被关掉,退出后必须回到 true;
     * 断言的是终端自己报告的属性,不是我们发出去的字节。
     */
    @Test
    void closeRestoresTerminalAttributes() throws Exception {
        enterTuiMode();

        assertFalse(echoEnabled(), "进入 TUI 模式后必须处于 raw 模式(ECHO 关闭)");
        assertFalse(terminal.getAttributes().getLocalFlag(Attributes.LocalFlag.ICANON),
                "进入 TUI 模式后必须处于 raw 模式(ICANON 关闭)");

        app.close();

        assertTrue(echoEnabled(), "退出后必须还原 ECHO,否则用户按键不回显,只能 reset 终端");
        assertTrue(terminal.getAttributes().getLocalFlag(Attributes.LocalFlag.ICANON),
                "退出后必须还原 ICANON(行缓冲)");
    }

    @Test
    void closeStopsTheEventLoop() throws Exception {
        enterTuiMode();
        assertTrue(app.runningForTest(), "刚进入时事件循环处于运行态");

        app.close();

        assertFalse(app.runningForTest(), "close() 必须先置 running=false,让事件循环退出后再动终端");
    }

    /**
     * 从未进入 TUI 模式的实例(构造成功但 {@code loop()} 未跑/已抛异常)也必须能安全 close。
     *
     * <p>{@code runAll} 用 try-with-resources 包住构造与 loop,这条路径真实存在:
     * 终端构建失败时 close 照样会被调用,此时 {@code terminal == null}。
     */
    @Test
    void closeWithoutTerminalIsSafe() throws Exception {
        Fullscreen neverEntered = Fullscreen.forTest(new TestProvider(false), new ToolRegistry(),
                PermissionGate.defaults(), Session.create(dir), dir, false, null);

        assertDoesNotThrow(neverEntered::close, "终端未建立时 close() 必须是无操作而不是 NPE");
        assertFalse(neverEntered.runningForTest());
    }

    @Test
    void closeIsIdempotent() throws Exception {
        enterTuiMode();

        assertDoesNotThrow(app::close, "首次 close 不应抛出");
        assertDoesNotThrow(app::close, "重复 close 不应抛出 —— try-with-resources 与显式 close 可能叠加");
    }

    /** 把 ESC 显式化成 {@code <ESC>},失败信息里才看得见序列。 */
    private static String escape(String s) {
        return s.replace("\u001B", "<ESC>");
    }

    /**
     * B4(P2):close() 必须中断仍在运行的 goal 驱动线程并补一次取消。
     *
     * <p>修复前 close() 只 interrupt/join worker,不处理 goalDriver(jcc-tui-goal 守护线程):
     * MCP/终端已关闭还原,驱动线程可能仍在发网络请求 / 写 session 转写。而 /goal stop
     * 快路径特意补了 loop.cancelCurrentTurn(),退出路径却漏了。
     *
     * <p>用反射注入 goalDriver 与 loop(不在生产代码里加平行接缝),驱动线程卡在可中断闩上,
     * 断言 close() 后收到中断、按有界 join 收口,且 loop.cancelCurrentTurn() 已置位。
     */
    @Test
    void closeInterruptsGoalDriverAndCancelsCurrentTurn(@TempDir Path dir) throws Exception {
        enterTuiMode();

        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean(false);
        Thread driver = new Thread(() -> {
            entered.countDown();
            try {
                release.await(); // 可中断点:close() 的 interrupt() 应把它唤醒
            } catch (InterruptedException e) {
                interrupted.set(true);
            }
        }, "jcc-tui-goal");
        driver.setDaemon(true);

        // 反射注入(先红阶段不改生产代码):goalDriver 字段 + loop 字段
        setPrivateField(app, "goalDriver", driver);
        AgentLoop loop = new AgentLoop(new TestProvider(false), new ToolRegistry(),
                PermissionGate.defaults(), Approver.alwaysAllow(),
                Session.create(dir.resolve("b4.jsonl")), dir, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS);
        setPrivateField(app, "loop", loop);

        driver.start();
        assertTrue(entered.await(5, TimeUnit.SECONDS), "驱动线程应已进入等待");

        app.close();
        // 采样放在兜底清理之前:修复前未被中断的 driver 仍是 alive,断言才不会假绿
        boolean wasInterrupted = interrupted.get();
        boolean stillAlive = driver.isAlive();
        boolean cancelled = cancelRequestedOf(loop);

        // 兜底:修复前 driver 未被中断,放它退出,别把 daemon 线程带到下一个用例
        release.countDown();
        driver.join(2_000);

        assertTrue(wasInterrupted,
                "close() 必须 interrupt() 仍在运行的 goalDriver(B4 修复前收不到中断)");
        assertFalse(stillAlive,
                "close() 应对 goalDriver 做有界 join,与 worker 同口径,别把退出拖住");
        assertTrue(cancelled,
                "close() 应补一次 loop.cancelCurrentTurn(),让当前轮按取消收口");
    }

    /** 反射注入 private 字段(测试缝隙,不在生产代码里加平行实现)。 */
    private static void setPrivateField(Object target, String name, Object value) throws Exception {
        java.lang.reflect.Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    /** 反射读取 AgentLoop 的取消标志(cancelRequested 为包私有字段,跨包不可直接读)。 */
    private static boolean cancelRequestedOf(AgentLoop loop) throws Exception {
        java.lang.reflect.Field f = AgentLoop.class.getDeclaredField("cancelRequested");
        f.setAccessible(true);
        return f.getBoolean(loop);
    }
}
