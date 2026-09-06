package dev.jclaudecode.mcp;

import java.io.IOException;

/** JSON-RPC / MCP 协议层错误(notes/15 §1:error 帧 code+message)。 */
public class McpProtocolException extends IOException {

    public McpProtocolException(String message) {
        super(message);
    }
}