package dev.jclaudecode.mcp;

import java.io.IOException;

/**
 * MCP 传输层(ADR-006 §2):协议消息以"一行一条 JSON-RPC"交换。
 * stdio 实现走子进程;测试用内存通道注入。
 */
public interface Transport {

    /** 发一行 JSON(消息末尾由实现加换行)。 */
    void send(String jsonLine) throws IOException;

    /** 读下一行;stream 关闭时抛可读 IOException。 */
    String receiveLine() throws IOException;

    void close() throws IOException;
}