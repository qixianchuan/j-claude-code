package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;

import java.nio.file.Path;

/**
 * 工具调用上下文(FR-04/ADR-003/notes/06):
 * - cwd:当前工作目录(由 loop 持有)
 * - fileState:会话级"已读文件"状态(read-before-write)
 * - askPermission:工具内主动请求权限回调(v0.2 预留;v0.1 传 null,
 *   loop 外部 PermissionGate 统一判断)
 */
public record ToolContext(Path cwd, FileStateCache fileState, PermissionAsker askPermission) {

    public ToolContext(Path cwd, FileStateCache fileState) {
        this(cwd, fileState, null);
    }

    public ToolContext(Path cwd) {
        this(cwd, new FileStateCache(), null);
    }

    /**
     * 工具内权限询问回调(v0.2,来自 opencode ToolContext.ask 学习):
     * 工具内部可主动请求权限,适用于"cwd 外文件操作"等动态场景。
     * v0.1 传 null,由 loop 外部 PermissionGate 统一判断。
     */
    @FunctionalInterface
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
