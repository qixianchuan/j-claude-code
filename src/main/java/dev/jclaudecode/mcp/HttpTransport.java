package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Streamable HTTP 传输(ADR-009 / notes/20 §4 + notes/22 旧协议兼容):
 * 复用 Transport 同步接口(发一行/读一行)。内部双模式:
 *
 * NEW(2025-03-26+,现状):
 * - POST 单一 MCP endpoint,body = 一行 JSON-RPC;Accept: application/json, text/event-stream
 * - 响应 202 → 无回话;application/json → 单 JSON-RPC;text/event-stream → 读帧取 response
 * - 会话:握手响应带 Mcp-Session-Id 则后续请求携带;404 → SessionExpired(上层重握手)
 *
 * LEGACY(2024-11-05 HTTP+SSE,notes/22):
 * - 双端点:GET 开 SSE 流收消息;POST 到流内 endpoint 事件给的 URI 发消息
 * - send = POST endpoint(fire);receiveLine = 同步读 GET SSE 流的下一个 message 事件
 * - 无会话头(旧协议本无)
 *
 * 探测(首次 receiveLine 时触发):先按 NEW POST 当前请求:
 *   成功(200/202)→ NEW;400/404/405 → GET 同 URL 等 SSE `endpoint` 事件 → LEGACY,
 *   并把该请求改投 endpoint、从流读回话。401/403/5xx → 不降级,直接报错。
 */
public final class HttpTransport implements Transport {

    /** 传输模式:NEW = 2025-03-26 Streamable HTTP;LEGACY = 2024-11-05 HTTP+SSE。 */
    enum Mode { NEW, LEGACY }

    private static final String ACCEPT = "application/json, text/event-stream";
    private static final String ACCEPT_SSE = "text/event-stream";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    /** legacy SSE 流单次读取超时(code review P2:旧 server 不回话时防永久阻塞)。 */
    private static final long LEGACY_READ_TIMEOUT_MS = 120_000;
    /** legacy 流读取用的守护线程池(每次 receiveLine 一个任务,可超时中断)。 */
    private static final ExecutorService LEGACY_POOL = Executors.newCachedThreadPool(new ThreadFactory() {
        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "jcc-mcp-legacy-read");
            t.setDaemon(true);
            return t;
        }
    });

    private final HttpClient http;
    private final URI startUrl;
    private final Map<String, String> headers;

    private Mode mode = null;                 // 探测后确定
    private URI postEndpoint;                 // NEW:startUrl;LEGACY:endpoint 事件给的 URI
    private String sessionId = null;          // Mcp-Session-Id(NEW,握手后设置)
    private String protocolVersion = null;    // MCP-Protocol-Version(NEW,协商后设置)

    private String pendingBody = null;        // 最近一次 send 的请求体(NEW 模式缓存)
    private String pendingRequestId = null;   // 最近一次 send 的请求 id(用于 SSE 流内匹配 response)
    private BufferedReader legacyIn = null;   // LEGACY:GET SSE 流
    private SseFrameParser legacyParser = new SseFrameParser();

    public HttpTransport(String url, Map<String, String> headers) {
        this.startUrl = URI.create(url);
        this.postEndpoint = startUrl;
        this.headers = headers == null ? Map.of() : headers;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(30))
                .build();
    }

    /** 握手成功后由 McpClient 设置会话与协议版本(NEW 模式)。 */
    public void setSession(String sessionId, String protocolVersion) {
        this.sessionId = sessionId;
        this.protocolVersion = protocolVersion;
    }

    public Mode mode() {
        return mode;
    }

    @Override
    public synchronized void send(String jsonLine) throws IOException {
        if (mode == Mode.LEGACY) {
            // 旧协议:所有消息(含通知)直接 POST 到 endpoint,fire-and-forget
            doLegacyPost(jsonLine);
            return;
        }
        if (isNotification(jsonLine)) {
            // NEW:通知立即 POST(202,无回话)。通知只会在首个请求(initialize)之后出现,
            // 此时模式已定;mode 仍为 null 时按 NEW 语义投递(startUrl)即可。
            doPost(jsonLine);
            return;
        }
        pendingBody = jsonLine;
        pendingRequestId = requestIdOf(jsonLine);
        // 若这是第一个请求且尚未探测,保持缓存;receiveLine 时探测并发送
    }

    /** 解析一行 JSON-RPC 请求的 id(通知/解析失败返回 null)。 */
    private static String requestIdOf(String jsonLine) {
        try {
            JsonNode node = MAPPER.readTree(jsonLine);
            return node.has("id") && !node.path("id").isNull() ? node.path("id").asText() : null;
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public synchronized String receiveLine() throws IOException {
        if (mode == Mode.LEGACY) {
            return readLegacyEvent();
        }
        if (pendingBody == null) {
            throw new IOException("HttpTransport:receiveLine 前必须先 send");
        }
        String body = pendingBody;
        // NEW 首次调用 → 探测:POST 若被 400/404/405 拒绝则降级 LEGACY 并重投
        if (mode == null) {
            String result = probeAndSend(body);
            pendingBody = null;
            return result;
        }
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

    /** 探测:先按 NEW POST;400/404/405 → 降级 LEGACY(开 GET 流等 endpoint 事件)后重投。 */
    private String probeAndSend(String body) throws IOException {
        HttpResponse<String> resp = rawPost(body, startUrl, ACCEPT);
        int status = resp.statusCode();
        if (status == 200 || status == 202) {
            mode = Mode.NEW;
            postEndpoint = startUrl;
            return handleResponse(resp);
        }
        if (status == 400 || status == 404 || status == 405) {
            // 可能是旧 HTTP+SSE server:GET 同 URL 开 SSE 流,等 endpoint 事件
            String endpointUri = openLegacyStream();
            mode = Mode.LEGACY;
            postEndpoint = URI.create(endpointUri);
            // 重投当前请求到旧 endpoint,再从 GET 流读回话
            doLegacyPost(body);
            return readLegacyEvent();
        }
        throw new IOException("MCP HTTP " + status + ": " + truncate(resp.body()));
    }

    /** GET startUrl 开 SSE 流,消费首个 endpoint 事件,返回发消息 URI(notes/22 §1)。 */
    private String openLegacyStream() throws IOException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(startUrl)
                .timeout(Duration.ofSeconds(60))
                .header("Accept", ACCEPT_SSE)
                .GET();
        for (var e : headers.entrySet()) {
            builder.header(e.getKey(), e.getValue());
        }
        HttpResponse<InputStream> resp;
        try {
            resp = http.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("HTTP 请求被中断", e);
        }
        if (resp.statusCode() != 200) {
            throw new IOException("MCP 旧协议探测失败:GET " + resp.statusCode());
        }
        legacyIn = new BufferedReader(new InputStreamReader(resp.body(), StandardCharsets.UTF_8));
        legacyParser = new SseFrameParser();
        // 读流直到拿到第一个完整事件(endpoint)
        while (true) {
            SseFrameParser.SseEvent ev = nextEvent();
            if (ev == null) {
                throw new IOException("MCP 旧协议 SSE 流提前结束,未收到 endpoint 事件");
            }
            String uri = ev.data().strip();
            if (!uri.isEmpty()) {
                // endpoint 事件可能只给路径(如 "/messages")→ 相对 startUrl 解析成绝对 URI
                return startUrl.resolve(uri).toString();
            }
        }
    }

    /** 从 GET SSE 流读下一个完整事件(带读超时,code review P2)。 */
    private SseFrameParser.SseEvent nextEvent() throws IOException {
        while (true) {
            String line = readLegacyLine();
            if (line == null) {
                return null; // 流结束
            }
            SseFrameParser.SseEvent ev = legacyParser.feedLine(line);
            if (ev != null) {
                return ev;
            }
        }
    }

    /**
     * 带超时读一行(code review P2):旧 server 若接受 POST 却从不回话,
     * 直接阻塞 readLine 会永久挂死。提交到守护线程池,超时即中断并抛错。
     */
    private String readLegacyLine() throws IOException {
        Future<String> future = LEGACY_POOL.submit(() -> {
            try {
                return legacyIn.readLine();
            } catch (IOException e) {
                return null; // 流被关闭 → 视为 EOF
            }
        });
        try {
            return future.get(LEGACY_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            closeLegacyStream(); // 关闭底层流,让阻塞的 readLine 退出
            throw new IOException("MCP 旧协议 SSE 流读取超时(" + LEGACY_READ_TIMEOUT_MS / 1000 + "s),连接已关闭");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            throw new IOException("读取被中断", e);
        } catch (ExecutionException e) {
            throw new IOException("旧协议流读取失败", e.getCause());
        }
    }

    /** LEGACY:读下一条 message 事件(旧协议 response 都在 GET 流上)。 */
    private String readLegacyEvent() throws IOException {
        while (true) {
            SseFrameParser.SseEvent ev = nextEvent();
            if (ev == null) {
                throw new IOException("MCP 旧协议 SSE 流已关闭");
            }
            String data = ev.data();
            if (data != null && !data.isBlank()) {
                return data;
            }
            // 空 data 事件(keep-alive)跳过
        }
    }

    /** LEGACY:POST 一条 JSON-RPC 到 endpoint(通知与请求同路,fire-and-forget)。 */
    private void doLegacyPost(String body) throws IOException {
        HttpResponse<String> resp = rawPost(body, postEndpoint, "application/json");
        // 202 或 200 均可;response 本身通过 GET 流送达,POST 回话忽略
        if (resp.statusCode() != 202 && resp.statusCode() != 200) {
            throw new IOException("MCP HTTP " + resp.statusCode() + ": " + truncate(resp.body()));
        }
    }

    /** NEW:POST 一条 JSON-RPC 并读回话;返回响应文本(JSON)或 202 占位。 */
    private String doPost(String body) throws IOException {
        return handleResponse(rawPost(body, postEndpoint, ACCEPT));
    }

    private HttpResponse<String> rawPost(String body, URI uri, String accept) throws IOException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(120))
                .header("Accept", accept)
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
        try {
            return http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("HTTP 请求被中断", e);
        }
    }

    /** 解析 200 响应(202/会话头捕获/JSON 或 SSE 体)。 */
    private String handleResponse(HttpResponse<String> resp) throws IOException {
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
        String contentType = resp.headers().firstValue("Content-Type").orElse("");
        String sid = resp.headers().firstValue("Mcp-Session-Id").orElse(null);
        if (sid != null && this.sessionId == null) {
            this.sessionId = sid;
        }
        if (contentType.contains("application/json")) {
            return resp.body();
        }
        if (contentType.contains("text/event-stream")) {
            return readSseForResponse(resp.body());
        }
        throw new IOException("MCP 未知 Content-Type: " + contentType);
    }

    /**
     * 从 SSE 响应体里取与当前请求(id)匹配的 response(notes/23 D4-①):
     * server 允许在 POST 的 SSE 流内先插发 notifications/requests 再发 response ——
     * 因此读完整流,跳过通知/其它 id 的消息,返回 id 匹配的那条;找不到则报错
     * (避免把首帧通知误当 response 交给上层导致死循环)。
     */
    private String readSseForResponse(String sseBody) throws IOException {
        SseFrameParser parser = new SseFrameParser();
        for (String line : sseBody.split("\\r\\n|\\r|\\n", -1)) {
            SseFrameParser.SseEvent ev = parser.feedLine(line);
            if (ev != null && ev.data() != null && !ev.data().isBlank()) {
                String data = ev.data();
                String id = requestIdOf(data);
                if (id != null && id.equals(pendingRequestId)) {
                    return data; // 命中当前请求的 response
                }
                // 通知(无 id)或其它 id:跳过(记录日志级,不上抛)
            }
        }
        throw new IOException("MCP SSE 流中未找到 id=" + pendingRequestId + " 的 response");
    }

    @Override
    public void close() {
        closeLegacyStream();
        // NEW 模式且已握手带会话:发 DELETE 终止会话(ADR-009 决策 3,SHOULD;失败忽略)
        if (mode == Mode.NEW && sessionId != null) {
            try {
                HttpRequest.Builder builder = HttpRequest.newBuilder(postEndpoint)
                        .timeout(Duration.ofSeconds(10))
                        .header("Mcp-Session-Id", sessionId)
                        .DELETE();
                for (var e : headers.entrySet()) {
                    builder.header(e.getKey(), e.getValue());
                }
                http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            } catch (Exception ignored) {
                // 会话终止失败不阻塞退出
            }
        }
    }

    /** 关闭 legacy GET SSE 流(幂等;使阻塞的 readLine 退出)。 */
    private void closeLegacyStream() {
        if (legacyIn != null) {
            try {
                legacyIn.close();
            } catch (IOException ignored) {
            }
            legacyIn = null;
        }
    }

    /** 会话过期异常:上层捕获后重新 Initialize(notes/20 §2.3)。 */
    public static final class SessionExpiredException extends IOException {

        /** 序列化版本号(阿里巴巴 Java 开发手册:异常类必须定义 serialVersionUID)。 */
        private static final long serialVersionUID = 1L;

        public SessionExpiredException(String message) {
            super(message);
        }
    }

    private static String truncate(String s) {
        return s == null ? "" : (s.length() <= 300 ? s : s.substring(0, 300) + "…");
    }
}
