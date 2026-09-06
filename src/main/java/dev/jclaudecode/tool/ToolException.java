package dev.jclaudecode.tool;

/** 工具执行失败(含权限拒绝),由执行器转成 is_error 的 tool_result(FR-21)。 */
public final class ToolException extends Exception {

    public ToolException(String message) {
        super(message);
    }

    public ToolException(String message, Throwable cause) {
        super(message, cause);
    }
}
