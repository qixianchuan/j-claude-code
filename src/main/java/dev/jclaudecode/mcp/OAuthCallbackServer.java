package dev.jclaudecode.mcp;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * MCP OAuth 本地回调 server(notes/149 D1,round 189):
 * 在 localhost 随机端口起 HTTP server,路径 {@code /callback} 接收授权重定向的 {@code ?code=}。
 * 仅接收 code 并同步返回;token 换取(access/refresh)留后续。
 *
 * <p>生命周期:{@link #start()} 起 server 并给出回调 URL;{@link #awaitCode(long)}
 * 阻塞到收到 code 或超时;{@link #close()} 停 server(start 后可重复 close,幂等)。
 */
final class OAuthCallbackServer implements AutoCloseable {

    private final CompletableFuture<String> codeFuture = new CompletableFuture<>();
    private HttpServer server;
    private String callbackUrl;

    /**
     * 启动回调 server(notes/149 D3):localhost 随机端口,路径 /callback。
     *
     * @return 回调 URL,形如 {@code http://127.0.0.1:<port>/callback}
     * @throws IOException 端口绑定失败
     */
    synchronized String start() throws IOException {
        if (server != null) {
            return callbackUrl;
        }
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/callback", this::handleCallback);
        server.start();
        callbackUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/callback";
        return callbackUrl;
    }

    /** 阻塞等待授权 code(notes/149 D2);授权异常(ExecutionException)视同未收到返回 null。 */
    String awaitCode(long timeoutMs) throws InterruptedException {
        try {
            return codeFuture.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            return null;
        } catch (java.util.concurrent.ExecutionException e) {
            return null; // 授权过程异常,与超时同样返回 null
        }
    }

    @Override
    public synchronized void close() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    private void handleCallback(HttpExchange exchange) throws IOException {
        URI uri = exchange.getRequestURI();
        String query = uri.getRawQuery() == null ? "" : uri.getRawQuery();
        String code = extractCode(query);
        if (code != null && !code.isBlank()) {
            codeFuture.complete(code);
            respond(exchange, 200, "授权成功,可关闭此页面。");
        } else {
            respond(exchange, 400, "缺少 code 参数,授权失败。");
        }
    }

    /** 从查询串提取 code 参数(notes/149 D1):{@code code=xxx} 首参优先,容忍 & 分隔。 */
    static String extractCode(String query) {
        if (query == null || query.isBlank()) {
            return null;
        }
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && pair.substring(0, eq).equals("code")) {
                return pair.substring(eq + 1);
            }
        }
        return null;
    }

    private static void respond(HttpExchange exchange, int status, String text) throws IOException {
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "text/plain; charset=utf-8");
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(body);
        }
    }
}
