package dev.jclaudecode.mcp;

import java.io.IOException;

/** JSON-RPC / MCP 协议层错误(notes/15 §1:error 帧 code+message)。 */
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