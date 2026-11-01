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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>R541(待修):权限应答的"窗口期"竞态 —— 迟到的键会改写已经决定的结果。</b>
 *
 * <p><b>根因</b>:{@code permRequest} 由 <b>worker 的 finally</b> 清空
 * ({@code choose()} 的 {@code finally { permRequest = null; }}),而主线程应答完就
 * 立刻返回。于是从"主线程写完 {@code result}/{@code answered} 并 {@code notifyAll()}"
 * 到"worker 被唤醒、跑完 finally"之间,{@code permRequest} 仍非 null —— 这段时间内
 * 到达的键会被 {@link Fullscreen#resolvePermissionIfPending} 当成<b>又一次应答</b>,
 * 并在 {@code synchronized (request)} 里<b>覆盖已经决定的结果</b>。
 *
 * <p><b>为什么不能按 P3 处理("只会把 ALLOW 翻成 DENY,方向 fail-safe")</b>:
 * 实测(N=200/序列;主线程应答后立刻投递第二个键,模拟连击 / 粘贴 / 终端缓冲已排队):
 * <ul>
 *   <li>{@code n → y}(Bash):<b>193/200</b> 最终为 {@code ALLOW_ONE}
 *       —— 用户按了拒绝,工具照样被放行;</li>
 *   <li>{@code y → s}(Bash):<b>195/200</b> 最终为 {@code ALLOW_SESSION}
 *       —— 一次授权被升级成整会话授权;</li>
 *   <li>{@code y → p}(Bash):<b>190/200</b> 最终为 {@code ALLOW_FOREVER}
 *       —— 一次授权被升级成<b>永久授权,并写入项目设置文件</b>;</li>
 *   <li>{@code y → p}(非 Bash):190/200 为 DENY —— 只有这一条受"p 仅 Bash"不变量保护。</li>
 * </ul>
 * 即窗口会<b>单方向扩大</b>权限(DENY→ALLOW、ALLOW_ONE→ALLOW_SESSION/ALLOW_FOREVER),
 * 不只是收窄。触发条件只是"两个键落在同一窗口内",而这个窗口在实测里赢下 96% 的几率,
 * 属于<b>正常操作节奏即可命中</b>,不是理论竞态。
 *
 * <p><b>修法(1 行,推荐)</b>:在 {@code resolvePermissionIfPending} 的
 * {@code synchronized (request)} 块内、{@code notifyAll()} 之后补一行
 * {@code permRequest = null;},让"pending"真正等于"待应答";worker 的
 * {@code finally { permRequest = null; }} 保留不动(幂等,且覆盖
 * {@code InterruptedException} 提前返回的泄漏路径)。修好后本类两条用例转绿,
 * 且 {@code hasPendingPermissionForTest()} 语义变为"答完立刻 false"
 * (现有用例只用它做"提交后等待",不依赖应答后的值,不受影响)。
 *
 * <p><b>本类与 {@code FullscreenPermissionPromptTest} 的关系</b>:那边锁"键 → 四档"的
 * 映射与不卡死;这边只锁"一次询问<b>只能被应答一次</b>"。分开成两个类,是为了让
 * 主链路保持可提交的绿色,而这条已知缺陷单独红着,修与不修一目了然。
 */
class FullscreenPermissionAnswerWindowTest {

    /** 有界等待上限:任何跨线程断言超时即 fail,绝不无限等待。 */
    private static final long TIMEOUT_MS = 2_000;

    /**
     * 轮数:单轮在未修复时有约 96% 概率命中竞态,20 轮可让"未修复却假绿"的概率趋近于零;
     * 修复后每轮都是确定性通过,轮数不带来 flakiness。
     */
    private static final int ROUNDS = 20;

    /**
     * 用户按 {@code n}(拒绝)后,窗口期内迟到的 {@code y} 不得把结果翻成允许。
     *
     * <p>这是方向最坏的一条:显式拒绝被静默放行,且用户界面上提示已经消失,
     * 不会有任何反馈告诉他"刚才的 n 被覆盖了"。
     */
    @Test
    void lateKeyCannotFlipDenyIntoAllow() {
        assertAnswerIsDecidedOnce('n', 'y', "Bash", Approver.PermissionChoice.DENY,
                "用户先按 n(拒绝),迟到的 y 把结果覆盖成允许");
    }

    /**
     * 用户按 {@code y}(只允许一次)后,窗口期内迟到的 {@code p} 不得把它升级为永久允许。
     *
     * <p>升级后果不只是本次执行:{@code ALLOW_FOREVER} 由 AgentLoop 写入项目设置文件,
     * 即一次误触会变成<b>跨会话的持久授权</b>。
     */
    @Test
    void lateKeyCannotEscalateAllowOneToAllowForever() {
        assertAnswerIsDecidedOnce('y', 'p', "Bash", Approver.PermissionChoice.ALLOW_ONE,
                "用户按 y(只允许一次),迟到的 p 把它升级为永久允许(会落盘)");
    }

    /**
     * 跑 {@link #ROUNDS} 轮:每轮"应答第一个键 → 立刻投递第二个键 → 等 worker 返回"。
     *
     * <p>刻意<b>不给 worker 调度机会</b>(应答后直接投递第二个键),因为窗口的定义就是
     * "主线程已应答、worker 尚未清空 {@code permRequest}"。这正是终端里连击 / 粘贴 /
     * 已排队缓冲键到达主循环的方式。
     *
     * @param first    用户的真实应答键
     * @param late     窗口期内迟到的键
     * @param tool     待确认工具名(决定 {@code p} 是否有效)
     * @param expected 期望最终落到 worker 的决策(= 第一个键的结果)
     * @param damage   竞态发生时的失败说明
     */
    private void assertAnswerIsDecidedOnce(char first, char late, String tool,
                                           Approver.PermissionChoice expected, String damage) {
        for (int round = 0; round < ROUNDS; round++) {
            Outcome outcome = runOnce(first, late, tool);
            assertFalse(outcome.lateKeyConsumed,
                    damage + ";已应答的请求必须立刻不再 pending,迟到的 '" + late
                            + "' 不得被当成第二次应答(第 " + round + " 轮)");
            assertEquals(expected, outcome.decision,
                    damage + "(第 " + round + " 轮)");
        }
    }

    /** 一轮的观测结果。 */
    private record Outcome(boolean lateKeyConsumed, Approver.PermissionChoice decision) {
    }

    /** 跑一轮:提交请求 → 应答 first → 立刻投递 late → 等 worker 返回。 */
    private Outcome runOnce(char first, char late, String tool) {
        Fullscreen app;
        try {
            Path dir = Files.createTempDirectory("perm-window");
            app = Fullscreen.forTest(new TestProvider(false), new ToolRegistry(),
                    PermissionGate.defaults(), Session.create(dir), dir, false, null);
        } catch (java.io.IOException e) {
            throw new AssertionError("测试夹具(临时目录/会话)创建失败", e);
        }
        Approver approver = app.approverForTest();
        AtomicReference<Approver.PermissionChoice> decided = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            try {
                decided.set(approver.choose(toolSpec(tool), emptyInput()));
            } catch (Throwable t) {
                failure.set(t);
            }
        }, "test-permission-window-worker");
        worker.setDaemon(true);
        worker.start();
        try {
            assertTrue(awaitPending(app), "worker 应已提交挂起请求");
            assertTrue(app.resolvePermissionIfPendingForTest(Keys.Key.charKey(first)),
                    "用户的第一个键应被当作应答消费");
            System.out.println("[diag] pendingAfterAnswer=" + app.hasPendingPermissionForTest());
            boolean lateConsumed = app.resolvePermissionIfPendingForTest(Keys.Key.charKey(late));
            worker.join(TIMEOUT_MS);
            assertFalse(worker.isAlive(), "应答后 approver 必须返回,不允许卡在 wait()");
            assertNull(failure.get());
            return new Outcome(lateConsumed, decided.get());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("等待 worker 时被中断", e);
        } finally {
            unblock(app, worker);
        }
    }

    private static boolean awaitPending(Fullscreen app) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TIMEOUT_MS);
        while (System.nanoTime() < deadline) {
            if (app.hasPendingPermissionForTest()) {
                return true;
            }
            Thread.onSpinWait();
        }
        return app.hasPendingPermissionForTest();
    }

    /** 兜底解阻塞:断言失败时也不能把 worker 永久留在 wait() 上。 */
    private static void unblock(Fullscreen app, Thread worker) {
        if (!worker.isAlive()) {
            return;
        }
        app.resolvePermissionIfPendingForTest(Keys.Key.charKey('n'));
        worker.interrupt();
        try {
            worker.join(TIMEOUT_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static ToolSpec toolSpec(String name) {
        return ToolSpec.of(name, "权限应答窗口测试用工具", JsonNodeFactory.instance.objectNode(), false);
    }

    private static JsonNode emptyInput() {
        return JsonNodeFactory.instance.objectNode();
    }
}
