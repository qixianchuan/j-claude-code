package dev.jclaudecode.tool;

/** 工具执行失败(含权限拒绝),由执行器转成 is_error 的 tool_result(FR-21)。 */
public final class ToolException extends Exception {

    /** 序列化版本号(阿里巴巴 Java 开发手册:异常类必须定义 serialVersionUID)。 */
    private static final long serialVersionUID = 1L;

    public ToolException(String message) {
        super(message);
    }

    /**
     * 构造带原因的工具异常。
     *
     * @param message 面向模型/用户的可读错误信息
     * @param cause   底层异常
     */
    public ToolException(String message, Throwable cause) {
        super(message, cause);
    }
}
