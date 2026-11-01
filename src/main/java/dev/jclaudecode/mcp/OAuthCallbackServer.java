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
    /** 期望的 state(notes/347,轮22):非 null 时回调必须原样带回,否则拒绝(RFC 6749 §10.12)。 */
    private volatile String expectedState;

    /**
     * 启动回调 server(notes/149 D3):localhost 随机端口,路径 /callback。
     *
     * @return 回调 URL,形如 {@code http://127.0.0.1:<port>/callback}
     * @throws IOException 端口绑定失败
     */
    synchronized String start() throws IOException {
        return start(null);
    }

    /**
     * 启动回调 server 并登记期望 state(notes/347,轮22):
     * 回调请求的 state 与期望值不符时返回 400 且不完成 codeFuture(CSRF 防护)。
     *
     * @param expectedState 期望的 state;null 表示不校验(兼容旧调用)
     */
    synchronized String start(String expectedState) throws IOException {
        if (server != null) {
            return callbackUrl;
        }
        this.expectedState = expectedState;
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
        // state 校验(notes/347,轮22):期望值已登记时,回调必须原样带回(RFC 6749 §10.12)
        String expected = expectedState;
        if (expected != null) {
            String returned = extractState(query);
            if (!expected.equals(returned)) {
                respond(exchange, 400, "state 校验失败,授权请求可能被篡改(CSRF 防护)。");
                return;
            }
        }
        if (code != null && !code.isBlank()) {
            codeFuture.complete(code);
            respond(exchange, 200, "授权成功,可关闭此页面。");
        } else {
            respond(exchange, 400, "缺少 code 参数,授权失败。");
        }
    }

    /** 从查询串提取 code 参数(notes/149 D1):{@code code=xxx} 首参优先,容忍 & 分隔。 */
    static String extractCode(String query) {
        return extractParam(query, "code");
    }

    /** 从查询串提取 state 参数(notes/347,轮22);与 extractCode 同解析口径。 */
    static String extractState(String query) {
        return extractParam(query, "state");
    }

    /** 查询串参数提取:{@code <key>=xxx} 首参优先,容忍 & 分隔。 */
    private static String extractParam(String query, String key) {
        if (query == null || query.isBlank()) {
            return null;
        }
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && pair.substring(0, eq).equals(key)) {
                // R543(P2-4)：取的是 rawQuery，必须按百分号解码一次。此前不解码，而
                // OAuthFlow 发往 token 端点时又对结果 urlEncode —— code 里真实存在的
                // + / = （Microsoft/Google/企业 IdP 常见）会被二次编码（abc%2Bdef → abc%252Bdef），
                // 服务端解出的是错 code → 永远 invalid_grant，且表现为“授权页成功、CLI 一直失败”。
                return decodePercent(pair.substring(eq + 1));
            }
        }
        return null;
    }

    /**
     * 百分号解码（按 RFC 6749：回调 query 以 application/x-www-form-urlencoded 语义解析，
     * 故 '+' 当空格）。解出的是**真实值**；下游 {@code OAuthFlow.urlEncode} 是手写 RFC 3986
     * 百分号编码（'+' 会被转成 %2B），因此两边口径合一："abc%2Bdef" → "abc+def" → "abc%2Bdef"。
     */
    private static String decodePercent(String raw) {
        try {
            return java.net.URLDecoder.decode(raw, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            // 畸形百分号序列（如 %zz）：退回原串，不抛
            return raw;
        }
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
