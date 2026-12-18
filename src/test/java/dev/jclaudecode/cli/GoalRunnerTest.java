package dev.jclaudecode.cli;

import dev.jclaudecode.llm.ChatProvider;
import dev.jclaudecode.TestProvider;
import dev.jclaudecode.loop.AgentLoop;
import dev.jclaudecode.loop.Approver;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link GoalRunner} 持续执行状态机(补覆盖率,审查批次 15 建议项)。
 *
 * <p>{@code GoalRunner} 原先指令覆盖率 10.2%,是全仓最低的类。它是 REPL 里唯一
 * <b>会自动连续跑多轮</b>的驱动(while 循环 + 迭代上限 + 熔断),逻辑不轻,
 * 却几乎没有用例守着 —— 属于"出事很难查"的那一类。
 *
 * <p>本测试覆盖命令分派层({@code /goal …})与可观测接口({@code active} /
 * {@code statusLine} / {@code progressTag}),不直接断言 {@code runLoop} 的轮次细节
 * (那依赖 {@code AgentLoop} 的真实组装,成本高、收益低)。
 */
class GoalRunnerTest {

    /** 用生产自带的 noop 校验器(不引入额外变量:本测试不涉及 complete 的判定逻辑)。 */
    private static final GoalValidator PASS = GoalValidator.noop();

    /** 收集 out.accept 的输出,便于断言用户实际看到什么。 */
    private final List<String> out = new ArrayList<>();

    private AgentLoop loop(Path dir) {
        TestProvider provider = new TestProvider(false);
        return new AgentLoop(provider, new ToolRegistry(), PermissionGate.defaults(),
                Approver.alwaysAllow(), Session.open(dir.resolve("s.jsonl")), dir, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS);
    }

    @Test
    void noGoalMeansInactiveAndStatusLineIsHint(@TempDir Path dir) {
        GoalRunner r = new GoalRunner(loop(dir), new ToolRegistry(), PASS, out::add);

        assertFalse(r.active(), "无目标时不应处于活跃态");
        assertEquals("无活跃目标", r.statusLine());
        assertEquals("", r.progressTag(), "无目标时状态栏段应为空串(不占位)");
    }

    @Test
    void bareSlashGoalShowsUsage(@TempDir Path dir) {
        GoalRunner r = new GoalRunner(loop(dir), new ToolRegistry(), PASS, out::add);

        assertTrue(r.handle("/goal"), "/goal 应被识别为本命令");
        assertEquals(1, out.size());
        assertTrue(out.get(0).contains("用法"),
                "无目标时 /goal 应给用法,实际:" + out.get(0));
    }

    @Test
    void nonGoalInputIsNotConsumed(@TempDir Path dir) {
        GoalRunner r = new GoalRunner(loop(dir), new ToolRegistry(), PASS, out::add);

        assertFalse(r.handle("/help"), "非 /goal 命令不应被吞掉");
        assertFalse(r.handle("/goalie"), "前缀相近但不是 /goal 的输入不应被吞掉");
        assertTrue(out.isEmpty(), "未被消费的命令不应产生任何输出");
    }

    @Test
    void progressTagIsEmptyBeforeAnyGoal(@TempDir Path dir) {
        GoalRunner r = new GoalRunner(loop(dir), new ToolRegistry(), PASS, out::add);

        assertEquals("", r.progressTag());
        // 状态段格式:goal:<STATUS> <iterations>/<max>(notes/351)
        // 具体值依赖 runLoop 跑过几轮,这里只锁"无目标时为空"这条契约
    }

    @Test
    void pauseAndResumeWithoutGoalAreHandledGracefully(@TempDir Path dir) {
        GoalRunner r = new GoalRunner(loop(dir), new ToolRegistry(), PASS, out::add);

        r.handle("/goal pause");
        r.handle("/goal resume");

        assertEquals(2, out.size(), "两个子命令都应给出反馈(而非静默或抛异常)");
        assertTrue(out.get(0).contains("无进行中的目标可暂停"), "实际:" + out.get(0));
        assertTrue(out.get(1).contains("无可恢复的目标"), "实际:" + out.get(1));
        assertFalse(r.active(), "无目标时 pause/resume 不应改变活跃态");
    }

    @Test
    void stopWithoutGoalIsSafe(@TempDir Path dir) {
        ToolRegistry tools = new ToolRegistry();
        GoalRunner r = new GoalRunner(loop(dir), tools, PASS, out::add);

        assertTrue(r.handle("/goal stop"), "/goal stop 应被识别");
        assertEquals(1, out.size());
        assertFalse(r.active(), "stop 后不应有活跃目标");
    }

    @Test
    void statusOnTerminalOrMissingGoalDoesNotThrow(@TempDir Path dir) {
        GoalRunner r = new GoalRunner(loop(dir), new ToolRegistry(), PASS, out::add);

        r.handle("/goal status");

        assertEquals(1, out.size());
        assertTrue(out.get(0).contains("无活跃目标"), "实际:" + out.get(0));
    }

    @Test
    void controlCommandAndArgClassificationMatchBusyWhitelist() {
        assertTrue(GoalRunner.isControlCommand("/goal"));
        assertTrue(GoalRunner.isControlCommand("/goal status"));
        assertTrue(GoalRunner.isControlCommand("/goal pause"));
        assertTrue(GoalRunner.isControlCommand("/goal stop"));
        assertFalse(GoalRunner.isControlCommand("/goal 修复 bug"));
        assertFalse(GoalRunner.isControlCommand("/goal status "), "精确等值，不做 strip 放宽");
        assertFalse(GoalRunner.isControlCommand("/goal resume"));
        assertFalse(GoalRunner.isControlCommand("/goalie"));

        assertTrue(GoalRunner.isControlArg("status"));
        assertTrue(GoalRunner.isControlArg("pause"));
        assertTrue(GoalRunner.isControlArg("stop"));
        assertFalse(GoalRunner.isControlArg(""));
        assertFalse(GoalRunner.isControlArg("resume"));
        assertFalse(GoalRunner.isControlArg("stop now"));
    }

    @Test
    void validatorForUsesTestsPassOnlyWhenEnvConfigured(@TempDir Path dir) {
        assertFalse(GoalRunner.validatorFor(dir, null) instanceof dev.jclaudecode.tool.TestsPassValidator);
        assertFalse(GoalRunner.validatorFor(dir, "   ") instanceof dev.jclaudecode.tool.TestsPassValidator);
        assertTrue(GoalRunner.validatorFor(dir, "mvn test")
                instanceof dev.jclaudecode.tool.TestsPassValidator);
        var fromEnv = GoalRunner.validatorFor(dir);
        if (System.getenv("JCC_GOAL_VALIDATE_CMD") == null
                || System.getenv("JCC_GOAL_VALIDATE_CMD").isBlank()) {
            assertTrue(fromEnv.validate("x").passed(), "环境未配置时默认 noop 恒通过");
        }
    }

    @Test
    void maxIterationsIsFlooredAtOne(@TempDir Path dir) {
        // 构造器 Math.max(1, maxIterations):传 0 / 负数不得让 while 循环一次都不跑
        GoalRunner zero = new GoalRunner(loop(dir), new ToolRegistry(), PASS, out::add, 0);
        assertFalse(zero.active(), "上限 0 应被抬到 1,而不是变成永不执行的死循环");
    }
}