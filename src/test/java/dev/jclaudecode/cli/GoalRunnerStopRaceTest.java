package dev.jclaudecode.cli;

import dev.jclaudecode.TestProvider;
import dev.jclaudecode.llm.AssistantTurn;
import dev.jclaudecode.llm.ChatProvider;
import dev.jclaudecode.llm.TurnRequest;
import dev.jclaudecode.loop.AgentLoop;
import dev.jclaudecode.loop.Approver;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.GoalState;
import dev.jclaudecode.tool.GoalValidator;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R537(notes/445):/goal stop 与 runLoop 推进线程的 TOCTOU 竞态回归。
 *
 * <p>TUI 线程形态:start/resume 在 {@code jcc-tui-goal} 驱动线程同步跑 runLoop,
 * stop 在输入线程置 {@code goal=null}。旧代码 while 条件与 catch 都判了空,但
 * try 块<b>之后</b>的 {@code goal.status()} 没有 —— stop 恰好落在 runOnce 返回
 * 与该行之间时 NPE,驱动线程裸死(全量测试输出里实际出现过:
 * {@code Exception in thread "jcc-tui-goal" NPE ... GoalRunner.runLoop:144})。
 *
 * <p><b>确定性复现</b>:provider 的 stream() 先卡在闩上,主线程此刻执行 stop
 * (此刻 goal 必为 null),再放闩让 runOnce 正常返回 —— 旧代码下一步必撞
 * {@code goal.status()} 的 NPE;新代码用入口快照,干净退出。
 */
class GoalRunnerStopRaceTest {

    /** 用生产 noop 校验器(本测试不涉及 complete 判定)。 */
    private static final GoalValidator PASS = GoalValidator.noop();

    /** 收集 out 输出(线程安全:驱动线程与断言线程都会读)。 */
    private final List<String> out = java.util.Collections.synchronizedList(new ArrayList<>());

    /** 卡在闩上的 provider:主调用先等放行闩,再返回正常答复。 */
    private static final class GatedProvider extends TestProvider {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);

        GatedProvider() {
            super(false);
        }

        @Override
        public AssistantTurn stream(TurnRequest request, ChatProvider.Listener listener)
                throws java.io.IOException {
            if (!request.tools().isEmpty()) {
                // 主调用:进入即报告,然后卡住 —— 让 stop 在 runOnce 进行中生效
                entered.countDown();
                try {
                    if (!release.await(10, TimeUnit.SECONDS)) {
                        throw new java.io.IOException("测试闩超时");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new java.io.IOException("测试闩被中断", e);
                }
            }
            return super.stream(request, listener);
        }
    }

    /**
     * stop 落在 runOnce 与迭代检查之间:驱动线程不得抛 NPE,输出里"目标已停止"
     * 只出现一次(stop 自己那次),且不得出现"[goal 终态]"(stop 不是终态)。
     */
    @Test
    void stopDuringRunningTurnDoesNotKillDriverThread(@TempDir Path dir) throws Exception {
        GatedProvider provider = new GatedProvider();
        // 共享同一 registry(生产接线形态):GoalTool 动态注册后,请求工具清单非空,
        // provider 才会走"主调用"路径并被闩住 —— 分开两个 registry 时清单恒空,闩不触发
        ToolRegistry tools = new ToolRegistry();
        AgentLoop loop = new AgentLoop(provider, tools, PermissionGate.defaults(),
                Approver.alwaysAllow(), Session.open(dir.resolve("s.jsonl")), dir, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS);
        GoalRunner runner = new GoalRunner(loop, tools, PASS, out::add);

        final Throwable[] failure = new Throwable[1];
        Thread driver = new Thread(() -> {
            try {
                runner.handle("/goal 把测试跑绿"); // 模拟 jcc-tui-goal:runLoop 同步长驻
            } catch (Throwable t) {
                failure[0] = t; // 旧代码在此捕获到 NPE;新代码应为 null
            }
        }, "jcc-tui-goal");
        driver.setDaemon(true);
        driver.start();

        // 1) 等 runOnce 真正进行中(provider 已进入)再 stop —— 精确命中竞态窗口
        assertTrue(provider.entered.await(10, TimeUnit.SECONDS), "provider 应已进入主调用");
        assertTrue(runner.handle("/goal stop"), "stop 应被识别");
        // 2) 放行:runOnce 正常返回,驱动线程走到 try 块之后的状态检查
        provider.release.countDown();

        driver.join(15_000);
        assertNull(failure[0], "驱动线程不得因 stop 竞态抛异常(R537 修复前这里是 NPE)");
        assertTrue(out.stream().anyMatch(s -> s.contains("目标已停止")), "stop 应给出用户提示");
        assertTrue(out.stream().noneMatch(s -> s.contains("[goal 终态]")), "stop 不是终态,不得打印终态文案");
        assertTrue(out.stream().noneMatch(s -> s.contains("异常中断")), "runOnce 正常返回,不应误报中断");
    }

    /**
     * B3(P2):while 条件与循环后收尾的单读快照回归(R537 残留窗口)。
     *
     * <p>修复前 {@code while (goal != null && goal.status() == PURSUING)} 与循环后的
     * {@code if (goal != null && goal.status().isTerminal())} 都是两次独立 volatile 读:
     * 第一次读到非 null 后,若 /goal stop 在两次读之间把 goal 置 null,第二次
     * {@code goal.status()} 即 NPE,驱动线程裸死。R537 只修了循环体,这两处被明确留作
     * "继续读原字段"(notes/445:39)。
     *
     * <p>本用例用反射高频翻转 goal 字段(模拟 stop 与推进线程并发),驱动线程反复求值
     * while 条件与收尾;用一个恒为 PAUSED 的状态让循环体不执行(无 runOnce/落盘开销),
     * 于是几十万次里双读窗口被反复命中。裸线程异常 JUnit 不会失败,故自行接住
     * (沿用 {@link #stopDuringRunningTurnDoesNotKillDriverThread} 的手法)。
     * 修复后两处都用入口快照 g,只解引用一次,任何翻转都不 NPE。
     */
    @Test
    void whileConditionAndTailAreNpeFreeUnderConcurrentGoalFlip(@TempDir Path dir) throws Exception {
        ToolRegistry tools = new ToolRegistry();
        TestProvider provider = new TestProvider(false);
        AgentLoop loop = new AgentLoop(provider, tools, PermissionGate.defaults(),
                Approver.alwaysAllow(), Session.open(dir.resolve("s.jsonl")), dir, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS);
        // out 用 noop:收尾打印在高频压测下会膨胀列表,且本用例只关心"不抛异常"
        GoalRunner runner = new GoalRunner(loop, tools, PASS, s -> { }, 1_000_000);

        java.lang.reflect.Field goalField = GoalRunner.class.getDeclaredField("goal");
        goalField.setAccessible(true);
        java.lang.reflect.Method runLoop = GoalRunner.class.getDeclaredMethod("runLoop");
        runLoop.setAccessible(true);

        // 恒为 PAUSED:while 条件第一次读非 null、第二次读 status!=PURSUING → 循环体不执行,
        // 但 while 条件与收尾的双读仍各求值一次,可高频压测
        GoalState paused = new GoalState("高频翻转", 1_000_000);
        paused.pause();

        final int rounds = 200_000;
        final Throwable[] failure = new Throwable[1];
        final AtomicBoolean flipping = new AtomicBoolean(true);

        Thread flipper = new Thread(() -> {
            while (flipping.get()) {
                // 模拟 /goal stop(置 null)与推进线程并发;两次 Field.set 不留停顿,
                // 把"第一次读到非 null、第二次读变 null"的窗口拉到最高频
                try {
                    goalField.set(runner, null);
                    goalField.set(runner, paused);
                } catch (IllegalAccessException e) {
                    throw new RuntimeException(e);
                }
            }
        }, "goal-flipper");
        flipper.setDaemon(true);
        flipper.start();

        Thread driver = new Thread(() -> {
            try {
                for (int i = 0; i < rounds; i++) {
                    runLoop.invoke(runner); // 生产同一个 runLoop,每次求值 while 条件 + 收尾
                }
            } catch (Throwable t) {
                failure[0] = t; // 裸线程异常 JUnit 不失败,必须自己接住
            }
        }, "jcc-tui-goal");
        driver.setDaemon(true);
        driver.start();

        driver.join(30_000);
        flipping.set(false);
        flipper.join(5_000);

        assertNull(failure[0],
                "while 条件/收尾修复前会在并发置 null 窗口内 NPE 裸死;单读快照后应归零");
    }
}
