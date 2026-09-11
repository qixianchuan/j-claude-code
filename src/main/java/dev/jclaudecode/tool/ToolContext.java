package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;

import java.nio.file.Path;

/**
 * 工具调用上下文(FR-04/ADR-003/notes/06):
 * - cwd:当前工作目录(由 loop 持有)
 * - fileState:会话级"已读文件"状态(read-before-write)
 * - askPermission:工具内主动请求权限回调(v0.2 预留;v0.1 传 null,
 *   loop 外部 PermissionGate 统一判断)
 * - checkpoints:文件检查点(notes/367,阶段十 G56)——写工具落盘前快照,
 *   供 /restore 回滚;直接构造上下文的测试默认拿空实现,不产生磁盘副作用
 *
 * 设计取舍:
 * - 做成 record(不可变)而非可变上下文对象:一次工具调用期间上下文不该被工具改写,
 *   需要跨调用共享的状态放进 {@link FileStateCache} 这类显式组件里;
 * - 本类<b>不含</b>中断/取消信号:超时与中断由 {@code invoke} 的
 *   {@code InterruptedException} 与各工具自己的超时参数承担(Bash 的 {@code timeout});
 * - 便利构造器逐级补齐默认值,测试里可以只给 cwd。
 *
 * 协作:由 loop 持有并在每次工具调用时传入;{@link Tool#invoke} 是唯一消费方。
 */
public record ToolContext(Path cwd, FileStateCache fileState, PermissionAsker askPermission,
                          Checkpoints checkpoints) {

    /**
     * 三参兼容构造器(既有调用方零改动):检查点取空实现。
     *
     * @param cwd           工作目录
     * @param fileState     会话级文件状态缓存
     * @param askPermission 工具内权限询问回调
     */
    public ToolContext(Path cwd, FileStateCache fileState, PermissionAsker askPermission) {
        this(cwd, fileState, askPermission, Checkpoints.noop());
    }

    /**
     * 无权限回调的上下文(headless / 批处理的常态)。
     *
     * @param cwd       工作目录
     * @param fileState 会话级文件状态缓存
     */
    public ToolContext(Path cwd, FileStateCache fileState) {
        this(cwd, fileState, null);
    }

    /**
     * 最小上下文:新建一份空的文件状态缓存、无权限回调。
     *
     * @param cwd 工作目录
     */
    public ToolContext(Path cwd) {
        this(cwd, new FileStateCache(), null);
    }

    /**
     * 工具内权限询问回调(v0.2,来自 opencode ToolContext.ask 学习):
     * 工具内部可主动请求权限,适用于"cwd 外文件操作"等动态场景。
     * v0.1 传 null,由 loop 外部 PermissionGate 统一判断。
     */
    @FunctionalInterface // 单方法,便于调用方直接传 lambda
    public interface PermissionAsker {
        /**
         * @param toolName 工具名
         * @param input    工具输入
         * @param reason   为什么需要确认(如"文件在工作目录之外")
         * @return true=允许本次;false=拒绝
         */
        boolean ask(String toolName, JsonNode input, String reason);
    }
}
