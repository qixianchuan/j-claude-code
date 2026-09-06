package dev.jclaudecode.mcp;

import java.io.IOException;

/**
 * 传输工厂(ADR-009):按 server 配置选 stdio 或 Streamable HTTP。
 * Cli/Fullscreen 连接 MCP 时统一走这里,避免各调用点重复分支。
 */
public final class Transports {

    private Transports() {
    }

    /** 按 server 配置创建传输;HTTP URL 为空/非法时抛可读 IOException(上层警告跳过)。 */
    public static Transport forServer(McpConfig.Server server) throws IOException {
        return switch (server.kind()) {
            case STDIO -> new StdioTransport(server.command());
            case HTTP -> {
                if (server.url() == null || server.url().isBlank()) {
                    throw new IOException("HTTP MCP server 缺少 url");
                }
                yield new HttpTransport(server.url(), server.headers());
            }
        };
    }
}
