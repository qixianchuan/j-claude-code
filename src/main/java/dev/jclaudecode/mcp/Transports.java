package dev.jclaudecode.mcp;

import java.io.IOException;

/**
 * 传输工厂(ADR-009):按 server 配置择一创建 stdio 或 Streamable HTTP 传输。
 * Cli/Fullscreen 连接 MCP 时统一走这里,避免各调用点重复 if/else 分支。
 *
 * <p>本类只做"按 kind 分派",不做连接、不探测协议——HTTP 侧的协议版本探测被有意推迟到
 * 首次请求时(见 {@link HttpTransport} 的类注释)。
 */
public final class Transports {

    private Transports() {
    }

    /**
     * 按 server 配置创建传输。
     *
     * <p><b>已知偏差(与早期文档不符):</b>本方法<b>不能</b>把所有"URL 有问题"的情况都
     * 收敛成 {@link IOException}。显式检查只有"url 为 null 或空白"一种;
     * 而 url 非空但格式非法时,{@link HttpTransport} 构造里的 {@link java.net.URI#create}
     * 抛的是<b>未检查</b>的 {@link IllegalArgumentException},会直接穿透本方法,
     * 不会被上面的 {@code throws IOException} 覆盖。
     * 调用方若需要兜底,应自行捕获 {@link RuntimeException}。
     *
     * @param server 来自 {@link McpConfig} 的 server 配置
     * @return 尚未发起任何 IO 的传输实例;调用方负责在使用完毕后 {@link Transport#close()}
     * @throws IOException STDIO:子进程启动失败;HTTP:url 为 null 或空白
     * @throws IllegalArgumentException HTTP:url 非空但格式非法(未检查异常,见上)
     */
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
