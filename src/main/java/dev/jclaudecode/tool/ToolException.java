package dev.jclaudecode.tool;

/**
 * 工具执行失败(含权限拒绝、参数非法、越界、文件状态过期),由执行器转成
 * is_error 的 tool_result 回填给模型(FR-21)。
 *
 * 使用约定:
 * - 这是<b>受检</b>异常,意在逼迫每个工具实现显式决定"失败该怎么办",而不是让它
 *   悄悄穿透到 AgentLoop 炸掉整个回合;
 * - message 是写给模型看的,必须说明"为什么失败"和"下一步能做什么"
 *   (如"请先用 Read 读取该文件"),不要塞堆栈或底层类名;
 * - 底层异常(如 {@code PatternSyntaxException}、{@code CharacterCodingException})
 *   应当转成它并保留 cause,便于日志排查。
 */
public final class ToolException extends Exception {

    /** 序列化版本号(阿里巴巴 Java 开发手册:异常类必须定义 serialVersionUID)。 */
    private static final long serialVersionUID = 1L;

    /**
     * 构造只有消息的工具异常。
     *
     * @param message 面向模型/用户的可读错误信息
     */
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
