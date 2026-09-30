package dev.jclaudecode.testing;

import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

/**
 * 测试用本地 HTTP 服务(审查批次 12 建议)。
 *
 * <p>仓库里有 16 个测试类各自 {@code HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0)}
 * → {@code start()} → {@code @AfterEach stop(0)} 这套样板,合计 25 处 server 生命周期。
 * 样板本身不难,但它有两个隐性成本:
 * <ul>
 *   <li><b>端口/基址拼接容易写错</b>。各文件里 "http://127.0.0.1:" + port 这行重复了
 *       25 次,一旦某处漏了 scheme 或写错主机名,排查方向很容易带偏。</li>
 *   <li><b>停服容易漏</b>。有些文件(如 ModelDiscoveryTest)压根没有 stop,依赖进程退出
 *       回收端口。把它做成 {@link AutoCloseable} 之后,漏停服会变成编译期可见的疏漏,
 *       而不只是一次偶发端口占用。</li>
 * </ul>
 *
 * <p>本类只做三件事:绑定环回随机端口、登记路径、算基址 URL。**不替代** handler 的写法
 * —— 各测试要验的响应形态差异很大(分块流、OAuth 重定向、SSE 尾包冲刷、SSRF 靶点),
 * 强行统一 handler 反而会削掉用例的表达力。分块流/长连接这类需要手动控流的场景,仍应
 * 直接用 {@link HttpServer} 原生 API(见 McpPushConsumeTest、HttpTransportIntegrationTest)。
 *
 * <p>用法:
 * <pre>{@code
 * try (TestHttpServer s = TestHttpServer.start()) {
 *     s.text("/a", 200, "hello");
 *     client.get(s.url("/a"));            // http://127.0.0.1:<port>/a
 * }
 * }</pre>
 *
 * <p>绑 127.0.0.1 而非 0.0.0.0:测试服务不该暴露到本机网卡上。
 */
public final class TestHttpServer implements AutoCloseable {

    private final HttpServer server;

    private TestHttpServer(HttpServer server) {
        this.server = server;
    }

    /** 已在环回随机端口上启动。调用方负责 {@link #close()}(或用 try-with-resources)。 */
    public static TestHttpServer start() {
        try {
            HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            s.start();
            return new TestHttpServer(s);
        } catch (IOException e) {
            throw new IllegalStateException("启动测试 HttpServer 失败", e);
        }
    }

    /** 登记一个自定义 handler(需要精细控流/分块/重定向时用)。 */
    public TestHttpServer context(String path, HttpHandler handler) {
        server.createContext(path, handler);
        return this;
    }

    /** 登记一个一次性文本响应。 */
    public TestHttpServer text(String path, int status, String body) {
        return text(path, status, "text/plain; charset=utf-8", body);
    }

    /** 登记一个一次性文本响应(指定 content-type)。 */
    public TestHttpServer text(String path, int status, String contentType, String body) {
        return context(path, ex -> {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", contentType);
            // 长度已知 → 用固定长度而非分块,客户端可正常结束读取
            ex.sendResponseHeaders(status, bytes.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(bytes);
            }
        });
    }

    /** 登记一个 JSON 响应(UTF-8)。 */
    public TestHttpServer json(String path, int status, String body) {
        return text(path, status, "application/json; charset=utf-8", body);
    }

    /** 登记一个 302,跳到 {@code location}。 */
    public TestHttpServer redirect(String path, String location) {
        return context(path, ex -> {
            ex.getResponseHeaders().set("Location", location);
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
    }

    /** 本次启动实际绑到的端口(0 表示由系统分配,故从 server 反查)。 */
    public int port() {
        return server.getAddress().getPort();
    }

    /** 拼出完整 URL,避免各测试重复 "http://127.0.0.1:" + port 这行。 */
    public String url(String path) {
        return "http://127.0.0.1:" + port() + path;
    }

    /** 只取基址(不带路径),供需要自己拼 Location 的场景。 */
    public String base() {
        return url("");
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
