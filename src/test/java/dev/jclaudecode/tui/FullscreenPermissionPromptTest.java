package dev.jclaudecode.tui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import dev.jclaudecode.TestProvider;
import dev.jclaudecode.loop.Approver;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.ToolRegistry;
import dev.jclaudecode.tool.ToolSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TUI 权限确认交互测试(P0-1):{@code Fullscreen.approver()} 与
 * {@code resolvePermissionIfPending(Keys.Key)} 这一对跨线程协商的完整行为锁定。
 *
 * <p><b>为什么这段必须单独测</b>:全仓只有这一处"用户按一下键就决定是否放行命令"。
 * worker 线程在 {@code synchronized (request) request.wait()} 上挂起,主线程读键后写结果并
 * {@code notifyAll()}。三个后果都只能靠线程级测试覆盖:
 * <ul>
 *   <li><b>安全性</b>:哪些键构成"允许"是安全边界 —— 尤其 <b>{@code p}(永久允许)必须仅对
 *       Bash 生效</b>,对 Write/Edit 等文件工具传 p 必须 DENY;</li>
 *   <li><b>不卡死</b>:应答丢失/唤醒失配会让 worker 永久停在 {@code wait()} 上,表现为
 *       "TUI 卡住、Ctrl+C 之外无响应"。因此本类每个用例都用<b>有界等待</b>(2 秒)断言
 *       worker 真的返回了,超时即 fail,而不是把测试进程挂住;</li>
 *   <li><b>不静默放行</b>:未应答时 approver 不得提前返回,返回 null 也不允许
 *       (调用方只判断"是否等于 DENY")。</li>
 * </ul>
 *
 * <p><b>驱动方式</b>:经 {@code forTest(...)} 构造(终端传 null,不碰真实 tty),
 * 用真实线程跑 {@code approver().choose(...)},断言侧调
 * {@code resolvePermissionIfPendingForTest(Key)} —— 后者与 {@code loop()} 内调用的是同一个
 * 方法,不是复制品。三个 {@code ...ForTest} 访问器都只改可见性,不改行为。
 *
 * <p><b>与 REPL 的关系</b>:REPL 侧同语义已抽成 {@code Cli.decodePermissionAnswer(String, boolean)},
 * 但那是<b>多字符</b>答案(输入 "yes"/"session" 再回车),TUI 侧是<b>单键</b>即时应答,两条
 * 链路无法共用同一个入口(包可见性也不同)。本类锁 TUI 侧的全部映射整表;
 * 两边的口径一致性目前只能靠"两侧各自的整表测试"保证,已在交付报告中记为遗留项。
 */
class FullscreenPermissionPromptTest {

    /** 有界等待上限:任何跨线程断言超时即 fail —— 坏实现不允许把 CI 挂住。 */
    private static final long TIMEOUT_MS = 2_000;

    /** 轮询挂起请求的间隔(仅用于等待 worker 提交请求,毫秒级)。 */
    private static final long POLL_MS = 5;

    @TempDir
    Path dir;

    // ===================== 允许三档:y / s / p(Bash) =====================

    @Test
    void yAllowsOnce() throws Exception {
        Fullscreen app = app();
        assertEquals(Approver.PermissionChoice.ALLOW_ONE,
                answer(app, "Bash", Keys.Key.charKey('y')),
                "y 应只允许本次执行,不得升级为会话/永久");
        assertEquals(Approver.PermissionChoice.ALLOW_ONE,
                answer(app, "Write", Keys.Key.charKey('y')),
                "y 对非 Bash 工具同样只允许本次执行");
    }

    @Test
    void sAllowsForSession() throws Exception {
        assertEquals(Approver.PermissionChoice.ALLOW_SESSION,
                answer(app(), "Bash", Keys.Key.charKey('s')),
                "s 应为本次会话允许(不落盘),不得降级为一次性,也不得升级为永久");
    }

    @Test
    void pOnBashAllowsForever() throws Exception {
        assertEquals(Approver.PermissionChoice.ALLOW_FOREVER,
                answer(app(), "Bash", Keys.Key.charKey('p')),
                "p + Bash 才是永久允许的唯一合法入口");
    }

    // ===================== 安全不变量:p 仅对 Bash =====================

    /**
     * "永久允许仅 Bash"是全仓明确的安全不变量(notes/04 §1;设置文件只对 Bash 落规则)。
     *
     * <p>对文件工具传 p 若被当成 ALLOW_FOREVER,等于把"允许一次改这个文件"变成
     * "永久允许改所有文件",爆炸半径从一次变成全部。这里逐个文件工具钉住。
     */
    @Test
    void pOnNonBashToolIsDenied() throws Exception {
        Fullscreen app = app();
        for (String tool : new String[]{"Write", "Edit", "Read", "Bashish", "bash"}) {
            assertEquals(Approver.PermissionChoice.DENY,
                    answer(app, tool, Keys.Key.charKey('p')),
                    "p 只对规范名 Bash 生效,对 " + tool + " 必须 DENY(永久允许仅 Bash 的安全不变量)");
        }
    }

    // ===================== 拒绝:显式 n / 其它键 / null =====================

    @Test
    void nDenies() throws Exception {
        assertEquals(Approver.PermissionChoice.DENY,
                answer(app(), "Bash", Keys.Key.charKey('n')),
                "n 必须是 DENY");
    }

    /**
     * "非 CHAR 键也视为一次应答,结果取默认 DENY"——注释里写死的口径,这里逐键验证。
     *
     * <p>反面后果有两个:若这些键不被消费,worker 会卡在 {@code wait()}(卡死);
     * 若被当成"允许",回车/ESC 就成了静默放行键。
     */
    @ParameterizedTest(name = "{0} 应 DENY 且不卡死")
    @MethodSource("keysThatMustDeny")
    void unrecognizedKeysDenyInsteadOfHanging(Keys.Key key) throws Exception {
        assertEquals(Approver.PermissionChoice.DENY,
                answer(app(), "Bash", key),
                "非 CHAR / 无法识别的键必须按默认拒绝处理: " + key);
    }

    static Stream<Keys.Key> keysThatMustDeny() {
        return Stream.of(
                new Keys.Key(Keys.Type.ENTER, 0),
                new Keys.Key(Keys.Type.ESC, 0),
                new Keys.Key(Keys.Type.BACKSPACE, 0),
                new Keys.Key(Keys.Type.DELETE, 0),
                new Keys.Key(Keys.Type.TAB, 0),
                new Keys.Key(Keys.Type.UP, 0),
                new Keys.Key(Keys.Type.PAGE_DOWN, 0),
                new Keys.Key(Keys.Type.CTRL_C, 0),
                new Keys.Key(Keys.Type.CTRL_L, 0),
                new Keys.Key(Keys.Type.PASTE, 0),
                Keys.Key.charKey('x'),
                Keys.Key.charKey('a'),
                Keys.Key.charKey(' '),
                Keys.Key.charKey('1'));
    }

    /**
     * {@code loop()} 只在 {@code key != null} 时调 resolve,但方法自身对 null 仍必须给出拒绝 ——
     * 未来若改成"先判断挂起请求再读键",null 也不能变成放行。
     */
    @Test
    void nullKeyDenies() throws Exception {
        assertEquals(Approver.PermissionChoice.DENY,
                answer(app(), "Bash", null),
                "null 键必须按默认拒绝处理");
    }

    // ===================== 大小写:Y / S / P / N 与消息键等价 =====================

    @Test
    void uppercaseAnswersWorkIdentically() throws Exception {
        Fullscreen app = app();
        assertEquals(Approver.PermissionChoice.ALLOW_ONE,
                answer(app, "Bash", Keys.Key.charKey('Y')), "Y 应等同 y");
        assertEquals(Approver.PermissionChoice.ALLOW_SESSION,
                answer(app, "Bash", Keys.Key.charKey('S')), "S 应等同 s");
        assertEquals(Approver.PermissionChoice.ALLOW_FOREVER,
                answer(app, "Bash", Keys.Key.charKey('P')), "P + Bash 应等同 p");
        assertEquals(Approver.PermissionChoice.DENY,
                answer(app, "Write", Keys.Key.charKey('P')), "P + 非 Bash 仍必须 DENY");
        assertEquals(Approver.PermissionChoice.DENY,
                answer(app, "Bash", Keys.Key.charKey('N')), "N 应等同 n");
    }

    // ===================== 时序:必须等、必须返回、不得残留 =====================

    /**
     * approver 必须<b>真的等</b>到应答才返回:提前返回等于提示被跳过、命令被静默放行。
     */
    @Test
    void approverWaitsUntilTheKeyIsAnswered() throws Exception {
        Fullscreen app = app();
        Approver approver = app.approverForTest();
        AtomicReference<Approver.PermissionChoice> decided = new AtomicReference<>();
        Thread worker = new Thread(() -> decided.set(approver.choose(toolSpec("Bash"), emptyInput())),
                "test-permission-blocking-worker");
        worker.setDaemon(true);
        worker.start();
        try {
            assertTrue(awaitPending(app), "worker 应已提交挂起请求");
            worker.join(200);
            assertTrue(worker.isAlive(),
                    "未应答前 approver 不得返回 —— 提前返回会让提示永远等不到结果");
            assertNull(decided.get(), "未应答前不应产生任何决策");

            assertTrue(app.resolvePermissionIfPendingForTest(Keys.Key.charKey('y')),
                    "有挂起请求时应答键必须被消费");
            worker.join(TIMEOUT_MS);
            assertFalse(worker.isAlive(), "应答后 approver 必须返回");
            assertEquals(Approver.PermissionChoice.ALLOW_ONE, decided.get());
        } finally {
            unblock(app, worker);
        }
    }

    /**
     * 连续两次询问不得复用上一次的答案:{@code answered} / 结果必须<b>按请求</b>重置。
     * 若把状态留在 Fullscreen 上而不是每次新建请求,第二次就会拿到上次的 ALLOW_ONE ——
     * 表现为"用户只按过一次 y,后面的命令全被放行"。
     */
    @Test
    void consecutiveRequestsDoNotInheritThePreviousAnswer() throws Exception {
        Fullscreen app = app();
        assertEquals(Approver.PermissionChoice.ALLOW_ONE,
                answer(app, "Bash", Keys.Key.charKey('y')), "第一次应答 y 应为 ALLOW_ONE");
        assertEquals(Approver.PermissionChoice.DENY,
                answer(app, "Bash", Keys.Key.charKey('n')),
                "第二次应答 n 必须重新决定为 DENY,不得继承上一次的 ALLOW_ONE");
    }

    /**
     * 无挂起请求时 resolve 必须返回 false,否则每个按键都会被权限应答吞掉(输入框彻底失效)。
     */
    @Test
    void keyIsNotConsumedWhenNothingIsPending() throws Exception {
        Fullscreen app = app();
        assertFalse(app.hasPendingPermissionForTest(), "新实例不应有挂起请求");
        assertFalse(app.resolvePermissionIfPendingForTest(Keys.Key.charKey('y')),
                "无挂起请求时不应消费按键");
        assertFalse(app.resolvePermissionIfPendingForTest(null),
                "无挂起请求时 null 键同样不应被消费");
    }

    /**
     * {@code --dangerously-skip-permissions} 下 approver 必须是常量放行:不提交请求、
     * 不等待用户 —— 否则界面会弹出无人应答的提示,worker 卡在 {@code wait()}。
     */
    @Test
    void bypassNeverAsks() throws Exception {
        Fullscreen app = app(true);
        AtomicReference<Approver.PermissionChoice> decided = new AtomicReference<>();
        Thread worker = new Thread(() -> decided.set(app.approverForTest().choose(toolSpec("Bash"), emptyInput())),
                "test-bypass-worker");
        worker.setDaemon(true);
        worker.start();
        worker.join(TIMEOUT_MS);
        assertFalse(worker.isAlive(), "bypass 下 approver 不得等待用户应答(界面不会有提示可答)");
        assertEquals(Approver.PermissionChoice.ALLOW_ONE, decided.get(),
                "bypass 应返回 ALLOW_ONE(常量放行)");
        assertFalse(app.hasPendingPermissionForTest(), "bypass 不应提交挂起请求");
    }

    // ===================== 辅助 =====================

    /**
     * 走一次完整链路:worker 提交请求 → 断言侧应答 → 断言 worker 在 {@link #TIMEOUT_MS} 内返回。
     *
     * <p>三条断言都在同一条路径上,因此每个用例都顺带覆盖了"不卡死":
     * 提交得到确认、键被消费、approver 按时返回、挂起请求被清空。
     *
     * @param app      被测实例
     * @param toolName 请求确认的工具名(决定 p 是否有效)
     * @param key      模拟用户按下的键(可为 null)
     * @return approver 给出的决策
     */
    private static Approver.PermissionChoice answer(Fullscreen app, String toolName, Keys.Key key)
            throws Exception {
        Approver approver = app.approverForTest();
        AtomicReference<Approver.PermissionChoice> decided = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            try {
                decided.set(approver.choose(toolSpec(toolName), emptyInput()));
            } catch (Throwable t) {
                failure.set(t);
            }
        }, "test-permission-worker");
        worker.setDaemon(true);
        worker.start();
        try {
            assertTrue(awaitPending(app),
                    "worker 应已提交挂起请求(否则接下来应答的键会丢失,worker 永久 wait)");
            assertTrue(app.resolvePermissionIfPendingForTest(key),
                    "有挂起请求时该键必须被消费,不得再走普通按键分发: " + key);
            worker.join(TIMEOUT_MS);
            assertFalse(worker.isAlive(),
                    "应答后 approver 必须返回;仍存活说明 wait/notifyAll 失配(卡死在 wait()): " + key);
            assertNull(failure.get(), () -> "approver 不应抛异常: " + failure.get());
            Approver.PermissionChoice result = decided.get();
            assertNotNull(result, "approver 必须给出决策(null 会被调用方当作放行)");
            assertFalse(app.hasPendingPermissionForTest(),
                    "应答后应清空挂起请求,否则下一个键会误答旧请求");
            return result;
        } finally {
            unblock(app, worker);
        }
    }

    /** 有界轮询等待 worker 提交请求;超时返回 false,由调用方 fail。 */
    private static boolean awaitPending(Fullscreen app) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TIMEOUT_MS);
        while (System.nanoTime() < deadline) {
            if (app.hasPendingPermissionForTest()) {
                return true;
            }
            Thread.sleep(POLL_MS);
        }
        return app.hasPendingPermissionForTest();
    }

    /**
     * 兜底解阻塞:即使断言提前失败,也不能把 worker 永久留在 {@code wait()} 上。
     *
     * <p>顺序:先用 n 应答(正常解锁路径)→ interrupt(兜住"没拿到挂起请求"的极端情况)→
     * 有界 join。线程是 daemon,最坏也不会阻止 JVM 退出。
     */
    private static void unblock(Fullscreen app, Thread worker) throws InterruptedException {
        if (!worker.isAlive()) {
            return;
        }
        app.resolvePermissionIfPendingForTest(Keys.Key.charKey('n'));
        worker.interrupt();
        worker.join(TIMEOUT_MS);
    }

    /** 测试实例:终端传 null(不建真实 tty),与生产构造仅差终端来源。 */
    private Fullscreen app() throws Exception {
        return app(false);
    }

    private Fullscreen app(boolean bypass) throws Exception {
        return Fullscreen.forTest(new TestProvider(false), new ToolRegistry(),
                PermissionGate.defaults(), Session.create(dir), dir, bypass, null);
    }

    private static ToolSpec toolSpec(String name) {
        return ToolSpec.of(name, "权限确认交互测试用工具", JsonNodeFactory.instance.objectNode(), false);
    }

    private static JsonNode emptyInput() {
        return JsonNodeFactory.instance.objectNode();
    }
}
