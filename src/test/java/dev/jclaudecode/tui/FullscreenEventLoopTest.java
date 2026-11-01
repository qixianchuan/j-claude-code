package dev.jclaudecode.tui;

import dev.jclaudecode.TestProvider;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.ToolRegistry;
import org.jline.terminal.Size;
import org.jline.terminal.Terminal;
import org.jline.terminal.impl.ExternalTerminal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TUI 事件循环与按键分发测试(P1-5)。
 *
 * <p><b>为什么这段此前 0 覆盖、又必须补</b>:{@code loop()} 是全仓唯一的事件循环,却只能经
 * {@code runAll} 进入 —— 而 {@code runAll} 自建系统终端,测试无法介入。于是三处**历史上真出过
 * 回归**的路径没有任何断言:
 * <ol>
 *   <li><b>尺寸变化必须整屏重绘</b>(审查 §2.6):清屏后若差分基准没丢弃,重算出的帧与上一帧
 *       逐行相同 → 差分为空 → 屏幕停在刚被清空的状态(用户看到整屏空白,直到下次按键)。
 *       这条**只有"帧内容不变时输出仍必须增加"的断言**才能钉住,换成"敲个键看有没有输出"是
 *       假绿 —— 按键本身就会改变帧。</li>
 *   <li><b>busy 时 CTRL_C 不退出</b>:Ctrl+C 是"停程序",ESC 才是"停本轮"。反过来会让用户
 *       在长任务里按 Ctrl+C 直接退出应用、丢失本轮输出。</li>
 *   <li><b>busy 时 ESC 不退出、只请求取消本轮</b>:R457 定义的分工。</li>
 * </ol>
 *
 * <p><b>两种驱动方式,各测各的</b>
 * <ul>
 *   <li>循环级(退出、渲染、尺寸重绘)经 {@code loopForTest()} + 管道喂键 —— 走真实读键路径;</li>
 *   <li>分发级(busy 语义)经 {@code handleForTest(key)} —— 与 {@code loop()} 内调的是同一个
 *       {@code handle()},不是复制品;用真实线程跑循环去测 busy 分支会引入时序不确定性,
 *       而这里要断言的是**分支选择**,与线程无关。</li>
 * </ul>
 *
 * <p><b>超时有界</b>:任何跨线程等待都用有界 join,polling 有上限 —— 坏实现不允许把 CI 挂住。
 */
class FullscreenEventLoopTest {

    /** 有界等待上限:循环退出、渲染出现都不得超过它。 */
    private static final long JOIN_MS = 3_000;

    /** 轮询间隔:循环的读键超时是 100ms,轮询比它细一档即可。 */
    private static final long POLL_MS = 10;

    @TempDir
    Path dir;

    private ByteArrayOutputStream out;
    private PipedOutputStream keys;
    private Terminal terminal;
    private Fullscreen app;

    /** 建实例并进入 TUI 模式;输入从管道来,主线程按需喂键。 */
    private void open() throws Exception {
        out = new ByteArrayOutputStream();
        keys = new PipedOutputStream();
        // 直接构造 ExternalTerminal:TerminalBuilder 在 surefire fork 里做系统探测要 20~40 秒
        terminal = new ExternalTerminal("fullscreen-loop-test", "xterm-256color",
                new PipedInputStream(keys), out, StandardCharsets.UTF_8);
        app = Fullscreen.forTest(new TestProvider(false), new ToolRegistry(),
                PermissionGate.defaults(), Session.create(dir), dir, false, terminal);
        app.enterTuiModeForTest();
        // 丢掉进入序列(备用屏幕/隐藏光标),后续对输出的断言只看"帧"
        out.reset();
    }

    /** 在独立线程跑循环,返回可 join 的线程与退出码/异常。 */
    private Thread startLoop(AtomicInteger exitCode, AtomicReference<Throwable> failure) {
        Thread t = new Thread(() -> {
            try {
                exitCode.set(app.loopForTest());
            } catch (Throwable e) {
                failure.set(e);
            }
        }, "fullscreen-loop-test");
        t.setDaemon(true);
        t.start();
        return t;
    }

    /** 喂键(写入管道并 flush;JLine 的 reader 是阻塞的,不 flush 收不到)。 */
    private void type(String s) throws Exception {
        keys.write(s.getBytes(StandardCharsets.UTF_8));
        keys.flush();
    }

    /**
     * 等 {@code needle} 出现在位置 {@code from} 之后;超时返回 false。
     *
     * <p>为什么不能只等"输出变长":一轮循环里清屏序列先落盘、帧后落盘,
     * 只等"有输出"会读到"已清屏但还没画"的中间态 —— 那正是要防的空白屏形态。
     *
     * <p>{@code from} 是<b>解码后字符串</b>的偏移,不是字节数 —— 输出里有中文(界面文案),
     * 一个汉字占 3 字节,拿字节偏移去切字符串会越界。{@link #markLen()} 就是为此存在的。
     */
    private boolean awaitContains(int from, String needle, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (output().indexOf(needle, Math.min(from, output().length())) >= 0) {
                return true;
            }
            Thread.sleep(POLL_MS);
        }
        return false;
    }

    /** 已写内容的**字符**长度(见 {@link #awaitContains} 的字节/字符偏移说明)。 */
    private int markLen() {
        return output().length();
    }

    private String output() {
        return out.toString(StandardCharsets.UTF_8);
    }

    /** 关掉所有资源;循环线程可能因终端关闭抛 IOException,这里不关心。 */
    private void shutdown(Thread t) throws Exception {
        if (t != null && t.isAlive()) {
            app.handleForTest(new Keys.Key(Keys.Type.ESC, 0));
            t.join(JOIN_MS);
        }
        app.close();
        keys.close();
    }

    @Test
    void loopExitsOnSlashExitAndReturnsZero() throws Exception {
        open();
        AtomicInteger code = new AtomicInteger(-1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread t = startLoop(code, failure);
        try {
            type("/exit\r");
            t.join(JOIN_MS);

            assertFalse(t.isAlive(), "/exit 后事件循环必须退出,否则终端交不还用户");
            assertNull(failure.get());
            assertEquals(0, code.get(), "正常退出码固定为 0");
            assertFalse(app.runningForTest(), "/exit 必须把 running 置 false");
        } finally {
            shutdown(t);
        }
    }

    @Test
    void loopRendersAFrameBeforeExit() throws Exception {
        open();
        AtomicInteger code = new AtomicInteger(-1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread t = startLoop(code, failure);
        try {
            type("a");
            assertTrue(awaitContains(0, ";1H", JOIN_MS),
                    "首次按键后必须渲染出帧(差分渲染的落点是 \\033[<行>;1H),否则界面是空白的。"
                            + "实际输出: " + output().replace("\u001B", "<ESC>"));
        } finally {
            shutdown(t);
        }
    }

    /**
     * 尺寸变化必须整屏重绘(审查 §2.6 的回归点)。
     *
     * <p><b>为什么只改高度</b>:宽度若一起变,帧内容本身就会变,差分非空 —— 那样即使
     * "丢弃差分基准"这行被删掉,测试也会绿。只改高度时新旧帧逐行相同,只有 {@code last = null}
     * 能让它重新按新高度合成,输出的有无就是那个布尔值的唯一可观测投影。
     */
    @Test
    void heightChangeForcesFullRedraw() throws Exception {
        open();
        AtomicInteger code = new AtomicInteger(-1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread t = startLoop(code, failure);
        try {
            type("a");
            assertTrue(awaitContains(0, ";1H", JOIN_MS), "首帧必须已渲染,否则本用例的前提不成立");

            // 等输出稳定,再取基线位置 —— 否则量到的是首帧写到一半的位置
            int stable = markLen();
            long deadline = System.currentTimeMillis() + JOIN_MS;
            while (System.currentTimeMillis() < deadline) {
                Thread.sleep(POLL_MS * 5);
                if (markLen() == stable) {
                    break;
                }
                stable = markLen();
            }
            int marker = markLen();

            // 只改高度:宽度保持 160,让"帧内容不变"这个前提成立
            int width = terminal.getWidth();
            terminal.setSize(new Size(width, Math.max(10, terminal.getHeight() / 2)));

            boolean redrawn = awaitContains(marker, ";1H", JOIN_MS);
            String tail = output().length() > marker ? output().substring(marker) : "";
            assertTrue(redrawn,
                    "尺寸变化后必须重绘。没有输出说明差分基准没被丢弃 —— 屏幕被清空却什么都没画,"
                            + "用户看到整屏空白直到下次按键(审查 §2.6 的原缺陷)");
            assertTrue(tail.contains(";1H"),
                    "尺寸变化后的重绘必须逐行落盘。实际尾部: "
                            + tail.replace("\u001B", "<ESC>"));
        } finally {
            shutdown(t);
        }
    }

    /** busy 时 CTRL_C 是"停程序"还是"停本轮"?R457 定的是后者:**不得退出**。 */
    @Test
    void ctrlCWhileBusyDoesNotExit() throws Exception {
        open();
        try {
            app.stateForTest().busy = true;

            app.handleForTest(new Keys.Key(Keys.Type.CTRL_C, 0));

            assertTrue(app.runningForTest(),
                    "运行中按 Ctrl+C 不得退出应用 —— 那会丢掉本轮输出;退出应交给 ESC 之外的显式路径");
            assertTrue(app.stateForTest().notice.contains("运行中"),
                    "必须给出提示说明为什么没退出,实际: " + app.stateForTest().notice);
        } finally {
            shutdown(null);
        }
    }

    /** busy 时 ESC 只请求取消本轮,不退出应用(R457 的分工)。 */
    @Test
    void escWhileBusyRequestsCancelWithoutExiting() throws Exception {
        open();
        try {
            app.stateForTest().busy = true;

            app.handleForTest(new Keys.Key(Keys.Type.ESC, 0));

            assertTrue(app.runningForTest(), "运行中按 ESC 只是取消本轮,不得退出应用");
            assertTrue(app.stateForTest().notice.contains("取消当前轮"),
                    "必须告知用户取消请求已发出,实际: " + app.stateForTest().notice);
        } finally {
            shutdown(null);
        }
    }

    /** 空闲时 ESC 才是"退出程序" —— 与 busy 分支形成对照,防止两条语义被合并。 */
    @Test
    void escWhileIdleExits() throws Exception {
        open();
        try {
            assertFalse(app.stateForTest().busy, "前提:空闲态");

            app.handleForTest(new Keys.Key(Keys.Type.ESC, 0));

            assertFalse(app.runningForTest(), "空闲时 ESC 必须退出应用");
        } finally {
            shutdown(null);
        }
    }

}
