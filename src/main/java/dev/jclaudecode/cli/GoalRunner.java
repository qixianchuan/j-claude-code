package dev.jclaudecode.cli;

import dev.jclaudecode.loop.AgentLoop;
import dev.jclaudecode.tool.GoalState;
import dev.jclaudecode.tool.GoalTool;
import dev.jclaudecode.tool.GoalValidator;
import dev.jclaudecode.tool.TestsPassValidator;
import dev.jclaudecode.tool.ToolRegistry;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Goal 持续执行驱动(notes/328,学自 soloncode-ref LoopScheduler 的循环口径,同步简化版):
 * while 活跃态 → 组装带目标上下文的提示 → 跑一轮 → 检查状态机。
 *
 * <p><b>线程口径</b>:REPL 主线程同步推进(目标模式是长驻前台任务);TUI 由
 * {@code jcc-tui-goal} 线程跑 runLoop,输入线程经 {@code /goal status|pause|stop}
 * 旁路读写(R534 复审 P1:控制命令必须在 busy 期间可达)。共享状态均已具备安全语义:
 * {@code goal} 为 volatile,{@link GoalState} 的 status 为 volatile、iterations 为
 * AtomicInteger,{@code ToolRegistry} 方法级同步 —— 控制命令与推进线程可并发。
 * volatile 只保证可见性不保证原子性,故 runLoop 的循环条件、循环体与收尾一律使用
 * <b>入口快照</b>(R537:直接多次解引用 volatile 字段会在 stop 置空的窗口内 NPE;
 * B3 补齐 while 条件与收尾两处残留,见 runLoop 注释)。</p>
 */
public final class GoalRunner {

    /** 默认迭代上限:防失控熔断(参照 GoalState.maxIterations)。 */
    static final int DEFAULT_MAX_ITERATIONS = 10;

    private final AgentLoop loop;
    private final ToolRegistry tools;
    private final GoalValidator validator;
    private final java.util.function.Consumer<String> out;

    /** 当前活跃目标;null = 无 goal 模式。volatile 供 /goal status 旁路读取。 */
    private volatile GoalState goal;

    public GoalRunner(AgentLoop loop, ToolRegistry tools, GoalValidator validator,
                      java.util.function.Consumer<String> out) {
        this(loop, tools, validator, out, DEFAULT_MAX_ITERATIONS);
    }

    /** 可注入迭代上限(测试用;生产走默认构造器)。 */
    GoalRunner(AgentLoop loop, ToolRegistry tools, GoalValidator validator,
               java.util.function.Consumer<String> out, int maxIterations) {
        this.loop = loop;
        this.tools = tools;
        this.validator = validator;
        this.out = out;
        this.maxIterations = Math.max(1, maxIterations);
    }

    private final int maxIterations;

    /** 验证器构造：JCC_GOAL_VALIDATE_CMD 显式配置时用 TestsPassValidator，否则 noop。 */
    public static GoalValidator validatorFor(Path cwd) {
        return validatorFor(cwd, System.getenv("JCC_GOAL_VALIDATE_CMD"));
    }

    /** 可测接缝：按显式传入的环境值构造验证器（空白视为未配置）。 */
    static GoalValidator validatorFor(Path cwd, String validateCmd) {
        return validateCmd != null && !validateCmd.isBlank()
                ? new TestsPassValidator(validateCmd, cwd)
                : GoalValidator.noop();
    }

    /** TUI busy 期间可放行的精确控制命令（无参用法查询也放行）。 */
    public static boolean isControlCommand(String text) {
        return text != null && (text.equals("/goal") || text.equals("/goal status")
                || text.equals("/goal pause") || text.equals("/goal stop"));
    }

    /** goal 子命令中只读写状态、不跑 runLoop 的那些。 */
    public static boolean isControlArg(String arg) {
        return arg != null && (arg.equals("status") || arg.equals("pause") || arg.equals("stop"));
    }

    /** 是否有目标在推进(PURSUING/PAUSED/BLOCKED)。 */
    public boolean active() {
        return goal != null && !goal.status().isTerminal();
    }

    /** 当前目标单行描述(无目标时给提示语);REPL 拦截普通输入时展示。 */
    public String statusLine() {
        return goal == null ? "无活跃目标" : goal.describe();
    }

    /**
     * 紧凑进度串(notes/351,轮26):TUI 状态栏常驻段用,如 {@code goal:PURSUING 3/10};
     * 无目标返回空串(状态栏不占位)。
     */
    public String progressTag() {
        if (goal == null) {
            return "";
        }
        return "goal:" + goal.status() + " " + goal.iterations() + "/" + goal.maxIterations();
    }

    /**
     * /goal 命令入口。
     *
     * @param arg 子命令:<条件> 开启 | status | pause | resume | stop
     * @return true=命令已消费;false=不是 /goal 命令
     */
    public boolean handle(String input) {
        if (input.equals("/goal")) {
            if (goal != null && !goal.status().isTerminal()) {
                out.accept(goal.describe());
            } else {
                out.accept("无活跃目标。用法: /goal <目标条件> 开启持续执行(默认上限 "
                        + DEFAULT_MAX_ITERATIONS + " 轮);/goal status|pause|resume|stop 控制");
            }
            return true;
        }
        if (!input.startsWith("/goal ")) {
            return false;
        }
        String arg = input.substring("/goal ".length()).strip();
        switch (arg) {
            case "status" -> out.accept(goal == null ? "无活跃目标。"
                    : goal.describe() + (goal.status().isTerminal() ? " | 已终态" : ""));
            case "pause" -> out.accept(goal != null && goal.pause()
                    ? "已暂停(/goal resume 恢复)" : "无进行中的目标可暂停");
            case "resume" -> {
                if (goal != null && goal.resume()) {
                    out.accept("已恢复,继续推进");
                    runLoop();
                } else {
                    out.accept("无可恢复的目标");
                }
            }
            case "stop" -> {
                goal = null;
                tools.unregister("goal");
                out.accept("目标已停止,退出目标模式");
            }
            default -> {
                // 开启新目标
                if (active()) {
                    out.accept("已有活跃目标,先 /goal stop 或 /goal pause 再开新的: " + goal.describe());
                    return true;
                }
                GoalState created = new GoalState(arg, maxIterations);
                this.goal = created;
                tools.register(new GoalTool(() -> this.goal, validator));
                out.accept("目标模式开启(迭代上限 " + created.maxIterations() + " 轮): " + arg);
                runLoop();
            }
        }
        return true;
    }

    /**
     * 持续执行主循环:活跃态 → 注入目标上下文跑一轮 → 终态/迭代检查。
     * 插话(notes/321)与压缩照常工作——runOnce 内部机制不变。
     *
     * <p>R537(TOCTOU 修复):TUI 下 stop 在输入线程置 {@code goal=null},与本线程的
     * 循环体并发。旧代码 while 条件与 catch 都判了空,但 try 块<b>之后</b>的
     * {@code goal.status()} 没有 —— stop 恰好落在 runOnce 返回与该行之间时 NPE,
     * 驱动线程裸死(全量测试输出里实际出现过)。现在 while 条件里就把 {@code goal}
     * 快照进局部变量 {@code g},循环体与循环后收尾一律用这份快照;try 后的迭代检查以
     * {@code goal == g} 守卫(已 stop 的目标不再做任何状态迁移),下一轮条件重新读
     * {@code goal} 生成新快照,自然退出。B3 补齐了 R537 留下的两处双读(while 条件
     * 与收尾);除"检测 stop 的 {@code goal == g} 比较"外,不再二次解引用 volatile 字段。
     */
    private void runLoop() {
        // B3(P2):while 条件与收尾都改为"单读快照" —— 与循环体 R537 的 g 同口径。
        // 修复前这两处是两次独立 volatile 读(goal != null && goal.status()):第一次读到
        // 非 null 后,若 /goal stop 在两次读之间把 goal 置 null,第二次 goal.status() 即 NPE,
        // 驱动线程裸死。R537 只修了循环体,这两处被 notes/445:39 明确留作"继续读原字段"。
        // 现在 goal 每轮只在 (g = goal) 里读一次,之后一律解引用快照 g,窗口归零。
        GoalState g;
        while ((g = goal) != null && g.status() == GoalState.Status.PURSUING) {
            int iteration = g.incrementIterations();
            out.accept("[goal 第 " + iteration + "/" + g.maxIterations() + " 轮]");
            try {
                loop.runOnce(goalPrompt(g, iteration), delta -> { });
            } catch (IOException | InterruptedException e) {
                // R534:/goal stop 会同时置 goal=null 并取消当前轮 —— 此时不得再说
                // "目标保持 PURSUING",否则与 handle("stop") 的"目标已停止"自相矛盾。
                out.accept(goal == null
                        ? "[goal 已停止]"
                        : "[goal 异常中断: " + e.getMessage() + " — 目标保持 PURSUING,可 /goal resume 或 /goal stop]");
                return;
            }
            // goal == g = 这轮跑完时目标仍是当前目标(没被 stop);被 stop 的目标
            // 不做迭代上限迁移 —— stop 语义是"立即退出",不是"又多跑了一轮"
            if (goal == g && g.status() == GoalState.Status.PURSUING && g.isIterationExceeded()) {
                g.markIterationLimited();
            }
        }
        // 收尾也用同一份快照 g(导致循环退出的那次读取),不再二次读 volatile 字段
        if (g != null && g.status().isTerminal()) {
            out.accept("[goal 终态] " + g.describe());
            tools.unregister("goal");
            goal = null;
        } else if (g != null) {
            // PAUSED/BLOCKED:可恢复态,保留工具注册,等 /goal resume
            out.accept("[goal " + g.status() + "] " + g.describe() + " — /goal resume 恢复 | /goal stop 放弃");
        }
    }

    /** 每轮注入的目标上下文提示(参照 LoopPromptBuilder 的状态感知口径;R537 起用循环体快照)。 */
    private String goalPrompt(GoalState g, int iteration) {
        return "[持续执行·第 " + iteration + "/" + g.maxIterations() + " 轮] 目标条件: " + g.condition()
                + "\n继续朝目标推进。可用 goal 工具: action=get 查看状态;"
                + " 认为已达成时 action=complete(会触发客观校验,未通过会退回继续);"
                + " 同一困境反复失败时 action=blocked。";
    }
}
