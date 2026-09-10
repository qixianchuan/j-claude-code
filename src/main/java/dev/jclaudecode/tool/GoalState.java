package dev.jclaudecode.tool;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Goal 状态机(notes/328,学自 soloncode-ref GoalState 的 6 态模型,裁剪为 5 态):
 * <pre>
 *   PURSUING ⇄ PAUSED → ACHIEVED | ITERATION_LIMITED
 *       ↓
 *     BLOCKED → (resume) → PURSUING
 * </pre>
 * 与参照的差异:去掉 BUDGET_LIMITED——本项目的 token 估算是粗粒度启发式,
 * 拿它做"烧钱熔断"会产生误熔断;迭代上限承担预算闸职责(notes/328 §2)。
 *
 * <p>线程口径:goal 循环在 REPL 主线程同步推进,状态变更全部发生在该线程;
 * volatile/Atomic 仅防御 /goal status 等只读旁路。</p>
 */
public final class GoalState {

    public enum Status {
        PURSUING, PAUSED, BLOCKED, ACHIEVED, ITERATION_LIMITED;

        public boolean isActive() {
            return this == PURSUING;
        }

        public boolean isTerminal() {
            return this == ACHIEVED || this == ITERATION_LIMITED;
        }

        public boolean isResumable() {
            return this == PAUSED || this == BLOCKED;
        }
    }

    private final String condition;
    private final int maxIterations;
    private volatile Status status = Status.PURSUING;
    private final AtomicInteger iterations = new AtomicInteger();

    public GoalState(String condition, int maxIterations) {
        this.condition = condition;
        this.maxIterations = Math.max(1, maxIterations);
    }

    /** PURSUING → PAUSED;非活跃态返回 false。 */
    public boolean pause() {
        if (status != Status.PURSUING) {
            return false;
        }
        status = Status.PAUSED;
        return true;
    }

    /** PAUSED/BLOCKED → PURSUING。 */
    public boolean resume() {
        if (!status.isResumable()) {
            return false;
        }
        status = Status.PURSUING;
        return true;
    }

    /** 标记达成(仅 PURSUING 可迁移;调用方必须已通过验证器)。 */
    public boolean achieve() {
        if (status == Status.PURSUING) {
            status = Status.ACHIEVED;
            return true;
        }
        return false;
    }

    /** 模型主动声明阻塞(PURSUING → BLOCKED)。 */
    public boolean markBlocked() {
        if (status == Status.PURSUING) {
            status = Status.BLOCKED;
            return true;
        }
        return false;
    }

    /** 迭代耗尽熔断(仅 PURSUING 可迁移)。 */
    public boolean markIterationLimited() {
        if (status == Status.PURSUING) {
            status = Status.ITERATION_LIMITED;
            return true;
        }
        return false;
    }

    /** 迭代计数 +1,返回累计值。 */
    public int incrementIterations() {
        return iterations.incrementAndGet();
    }

    public boolean isIterationExceeded() {
        return iterations.get() >= maxIterations;
    }

    public String condition() {
        return condition;
    }

    public int maxIterations() {
        return maxIterations;
    }

    public Status status() {
        return status;
    }

    public int iterations() {
        return iterations.get();
    }

    /** 单行状态描述(/goal status 输出)。 */
    public String describe() {
        return "目标: " + condition + " | 状态: " + status + " | 迭代: "
                + iterations.get() + "/" + maxIterations;
    }
}
