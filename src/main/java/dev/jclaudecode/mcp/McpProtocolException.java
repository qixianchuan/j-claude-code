package dev.jclaudecode.mcp;

import java.io.IOException;

/**
 * JSON-RPC / MCP 协议层错误(notes/15 §1:error 帧的 code + message)。
 *
 * <p>继承 {@link IOException} 而非 RuntimeException,是刻意的:MCP 调用在调用链上
 * 与文件读写、子进程通信一样属于"外部 IO",上层统一按 IOException 处理并降级为
 * 可读提示,不需要为协议错误单独准备一条 catch 路径。
 *
 * <p>抛出方:{@link JsonRpcClient#call}(error 帧)、{@code McpClient#callTool}
 * (工具 {@code isError})。适配器层({@code McpTool} 等)会把它转成
 * {@code ToolException},以免协议细节泄漏到工具框架之外。
 */
public class McpProtocolException extends IOException {

    /** 序列化版本号(阿里巴巴 Java 开发手册:异常类必须定义 serialVersionUID)。 */
    private static final long serialVersionUID = 1L;

    /**
     * 构造协议层错误。
     *
     * @param message 含错误码与错误描述的可读信息
     */
    public McpProtocolException(String message) {
        super(message);
    }
}