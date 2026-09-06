package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

/**
 * Streamable HTTP 传输(ADR-009 / notes/20 §4):
 * 复用 Transport 同步接口(发一行/读一行),底层每次 send 对应一次 HTTP POST。
 *
 * 协议要点(notes/20 §2):
 * - POST 单一 MCP endpoint,body = 一行 JSON-RPC;Accept: application/json, text/event-stream
 * - 响应 202 → 无回话(notification/response 被接受);application/json → 单 JSON-RPC;
 *   text/event-stream → 读帧,取其中与当前请求关联的 response
 * - 会话:握手后服务端可给 Mcp-Session-Id,此后所有请求携带;404 → SessionExpired(上层重握手)
 * - 协议版本头:MCP-Protocol-Version(协商后携带)
 *
 * 说明:Transport 的 send/receive 是分离的,但 HTTP 是"POST 一整条"语义,因此
 * 本实现把"receiveLine"设计为:每次 receiveLine 触发一次对上次 send 的等待。
 * 具体由调用方(JsonRpcClient)以 send→receiveLine 成对使用(与 stdio 相同),内部
 * 用 pendingPost 记忆最近一次请求,收到响应前同步阻塞。
 */
public final class HttpTransport implements Transport {

    private static final String ACCEPT = "application/json, text/event-stream";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final HttpClient http;
    private final URI endpoint;
    private final Map<String, String> headers;
    private String sessionId = null;          // Mcp-Session-Id(握手后设置)
    private String protocolVersion = null;    // MCP-Protocol-Version(协商后设置)

    private String pendingBody = null;        // 最近一次 send 的请求体

    public HttpTransport(String url, Map<String, String> headers) {
        this.endpoint = URI.create(url);
        this.headers = headers == null ? Map.of() : headers;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(30))
                .build();
    }

    /** 握手成功后由 McpClient 设置会话与协议版本。 */
    public void setSession(String sessionId, String protocolVersion) {
        this.sessionId = sessionId;
        this.protocolVersion = protocolVersion;
    }

    @Override
    public synchronized void send(String jsonLine) throws IOException {
        // 通知(JSON-RPC 无 "id" 字段)→ stdio 语义是 fire-and-forget,HTTP 下应立即 POST
        // (202 Accepted,无回话),而不是缓存等 receiveLine(那样会被下一次 call 覆盖丢失)。
        if (isNotification(jsonLine)) {
            doPost(jsonLine);
            return;
        }
        pendingBody = jsonLine;
    }

    @Override
    public synchronized String receiveLine() throws IOException {
        if (pendingBody == null) {
            throw new IOException("HttpTransport:receiveLine 前必须先 send");
        }
        String body = pendingBody;
        pendingBody = null;
        return doPost(body);
    }

    /** 判断一行 JSON-RPC 是否为通知(无 id 字段)。 */
    private static boolean isNotification(String jsonLine) {
        try {
            return !MAPPER.readTree(jsonLine).has("id");
        } catch (Exception e) {
            return false;
        }
    }

    /** POST 一条 JSON-RPC 并读回话;返回响应文本(JSON)或 202 占位。 */
    private String doPost(String body) throws IOException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofSeconds(120))
                .header("Accept", ACCEPT)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (sessionId != null) {
            builder.header("Mcp-Session-Id", sessionId);
        }
        if (protocolVersion != null) {
            builder.header("MCP-Protocol-Version", protocolVersion);
        }
        for (var e : headers.entrySet()) {
            builder.header(e.getKey(), e.getValue());
        }

        HttpResponse<String> resp;
        try {
            resp = http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("HTTP 请求被中断", e);
        }

        int status = resp.statusCode();
        if (status == 202) {
            return "202"; // 占位:通知/response 被接受,无回话
        }
        if (status == 404 && sessionId != null) {
            throw new SessionExpiredException("会话已过期(404),需重新 Initialize");
        }
        if (status != 200) {
            throw new IOException("MCP HTTP " + status + ": " + truncate(resp.body()));
        }
        // 握手响应可能带 Mcp-Session-Id(此时上层尚未设置,由调用方解析)
        String contentType = resp.headers().firstValue("Content-Type").orElse("");
        String sid = resp.headers().firstValue("Mcp-Session-Id").orElse(null);
        if (sid != null && this.sessionId == null) {
            this.sessionId = sid;
        }

        if (contentType.contains("application/json")) {
            return resp.body();
        }
        if (contentType.contains("text/event-stream")) {
            return readSseResponse(resp.body());
        }
        throw new IOException("MCP 未知 Content-Type: " + contentType);
    }

    /** 从 SSE 响应体文本里读第一个完整事件(本实现消费 tools,取首帧即可)。 */
    private static String readSseResponse(String sseBody) throws IOException {
        SseFrameParser parser = new SseFrameParser();
        // 注意:split 必须带 -1 保留尾部空串 —— SSE 帧以空行结束,末尾空行若被
        // split 丢弃(默认行为),解析器永远等不到帧结束符,导致读不到事件。
        for (String line : sseBody.split("\\r\\n|\\r|\\n", -1)) {
            SseFrameParser.SseEvent ev = parser.feedLine(line);
            if (ev != null) {
                return ev.data();
            }
        }
        throw new IOException("MCP SSE 流未返回任何事件");
    }

    @Override
    public void close() {
        // HTTP 无持久连接需关闭;客户端句柄由 GC 回收
    }

    /** 会话过期异常:上层捕获后重新 Initialize(notes/20 §2.3)。 */
    public static final class SessionExpiredException extends IOException {
        public SessionExpiredException(String message) {
            super(message);
        }
    }

    private static String truncate(String s) {
        return s == null ? "" : (s.length() <= 300 ? s : s.substring(0, 300) + "…");
    }
}
