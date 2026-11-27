package dev.jclaudecode.mcp;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * OPEN-ITEMS §2.1 先红后绿验收:HttpTransport 的 POST 响应体必须有上限。
 *
 * <p><b>为什么用系统属性把上限调小</b>:默认上限是 4MiB,真发一个 4MiB+ 的响应才能触发,
 * 既慢又会在"修复前"把 4MiB 读进堆(正是要消灭的行为)。测试侧注入一个小上限
 * ({@link #SMALL_LIMIT}),发一份明显超过它的响应,就能在毫秒级、极小内存下确定性地
 * 走通"超限"分支。JVM 内改不了环境变量,系统属性接缝是唯一可控注入点(与
 * {@code Timeouts#idleMillis()} 的 {@code jcc.api.idle.timeout.ms} 同款)。
 *
 * <p><b>为什么测试侧独立钉住上限、不引用生产常量</b>:若断言写成
 * {@code reportedLimit == BoundedBodyHandlers.DEFAULT_MAX_BYTES},生产把上限改大时该断言
 * 仍恒成立,退化成"零命中式假绿"(与 TimeoutsConnectResponseBoundaryTest 同款取舍)。
 * 这里硬编码 {@link #SMALL_LIMIT} 并与注入值双向比对,生产若不读接缝就当场红。
 *
 * <p><b>"有界"为什么不赌 GC</b>:峰值内存采样依赖 GC 时机,时灵时不灵。改用更稳的判据 ——
 * 报错消息里可解析的"已读取字节数",断言它 {@code <=} 上限 + 一个小常量:若实现是
 * "先 readAllBytes 再判断",这个数会等于整份超限响应的大小(远大于上限),当场红。
 *
 * <p><b>先红预期</b>(生产代码未改,仍是 {@code BodyHandlers.ofString} 全量入堆):
 * 超限响应被整份读入并当作成功返回,{@code assertThrows(IOException.class, ...)} 精确失败;
 * 两个正常响应用例(JJSON/SSE 逐字)本来就绿 —— 对照组绿恰好证明驱动脚手架正确,
 * 红只来自"缺上限"这一个功能缺口,不是环境或断言写错。
 */
@ResourceLock(Resources.SYSTEM_PROPERTIES)
class HttpTransportBoundedResponseTest {

    /** 测试侧独立钉住的小上限:刻意不引用生产侧具名常量(见类注释)。 */
    private static final long SMALL_LIMIT = 4096L;
    /**
     * 允许"已读取字节数"比上限多出的常量:容忍底层一次缓冲读取,但必须远小于整份
     * 超限响应(本用例响应 = 上限×16),否则"有界"断言就失去约束力。
     */
    private static final long READ_TOLERANCE = 64L;
    /** 生产侧限流抽象读取的系统属性接缝名(测试只注入,不 import 生产类)。 */
    private static final String PROP = "jcc.http.max.response.bytes";
    private static final String REQUEST = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}";
    /** 报错里"已读取/上限"字节数的可解析格式(与生产实现约定)。 */
    private static final Pattern REPORT = Pattern.compile("已读取=(\\d+) 字节, 上限=(\\d+) 字节");

    private String prevProp;

    @BeforeEach
    void armSmallLimit() {
        prevProp = System.getProperty(PROP);
        System.setProperty(PROP, Long.toString(SMALL_LIMIT));
    }

    @AfterEach
    void restoreLimit() {
        if (prevProp == null) {
            System.clearProperty(PROP);
        } else {
            System.setProperty(PROP, prevProp);
        }
    }

    /** ① + ②:超上限响应必须以"可读、含字节数/上限、读取有界"的 IOException 终止。 */
    @Test
    void oversizedResponseThrowsReadableIOExceptionWithBoundedRead() throws Exception {
        byte[] big = new byte[(int) (SMALL_LIMIT * 16)]; // 64 KiB,明显超限
        Arrays.fill(big, (byte) 'A');
        HttpServer server = serve("application/json", big);
        try {
            HttpTransport transport = newTransport(server);
            try {
                IOException ex = assertThrows(IOException.class, () -> oneRequest(transport),
                        "超限响应必须以 IOException 终止:不能全量入堆当成功,也不能是 OOM / JSON 解析错误");
                String msg = String.valueOf(ex.getMessage());
                assertTrue(msg.contains("响应体超过上限"),
                        "报错须明确指向响应体超限,而不是含糊的 JSON 解析失败: " + msg);
                assertTrue(msg.contains("字节"), "报错须含字节数: " + msg);
                Matcher m = REPORT.matcher(msg);
                assertTrue(m.find(), "报错须含可解析的『已读取/上限』字节数: " + msg);
                long reportedRead = Long.parseLong(m.group(1));
                long reportedLimit = Long.parseLong(m.group(2));
                assertEquals(SMALL_LIMIT, reportedLimit, "消息里的上限必须等于注入的上限");
                assertTrue(reportedRead <= SMALL_LIMIT + READ_TOLERANCE,
                        "实际读取字节数必须有界(≤ 上限 + " + READ_TOLERANCE + "),实际 " + reportedRead
                                + ";若等于整份响应大小,说明实现是全量读入后再判断(而非边读边限流)");
                assertFalse(msg.contains("OutOfMemory"), "不得退化成 OOM: " + msg);
            } finally {
                transport.close();
            }
        } finally {
            server.stop(0);
        }
    }

    /** ③-a:正常大小的 application/json 响应逐字不变(含 UTF-8 多字节字符)。 */
    @Test
    void normalJsonResponseIsByteForByteIntact() throws Exception {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"ok\":true,\"text\":\"逐字unchanged-é中\"}}";
        assertNormalBodyIntact("application/json", body, body);
    }

    /** ③-b:正常大小的 text/event-stream 响应逐字不变(守住 SSE 分派 / split / flush 路径)。 */
    @Test
    void normalSseResponseIsByteForByteIntact() throws Exception {
        String data = "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"text\":\"SSE逐字-é中\"}}";
        String sse = "event: message\ndata: " + data + "\n\n";
        assertNormalBodyIntact("text/event-stream", sse, data);
    }

    @Test
    void postReportsResponseBodyIdleTimeout() throws Exception {
        String key = "jcc.api.idle.timeout.ms";
        String previous = System.getProperty(key);
        var release = new java.util.concurrent.CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/mcp", ex -> {
            try (ex) {
                ex.getRequestBody().readAllBytes();
                ex.getResponseHeaders().set("Content-Type", "application/json");
                ex.sendResponseHeaders(200, 0);
                ex.getResponseBody().write('{');
                ex.getResponseBody().flush();
                release.await(5, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        System.setProperty(key, "100");
        server.start();
        HttpTransport transport = newTransport(server);
        try {
            IOException failure = assertThrows(IOException.class, () -> oneRequest(transport));
            assertTrue(failure.getMessage().contains("响应体空闲超时"), failure::getMessage);
        } finally {
            release.countDown();
            transport.close();
            server.stop(0);
            if (previous == null) {
                System.clearProperty(key);
            } else {
                System.setProperty(key, previous);
            }
        }
    }

    private void assertNormalBodyIntact(String contentType, String rawBody, String expected) throws Exception {
        byte[] bytes = rawBody.getBytes(StandardCharsets.UTF_8);
        assertTrue(bytes.length < SMALL_LIMIT,
                "本用例的响应体必须小于注入上限,否则测的就不是正常路径(size=" + bytes.length + ")");
        HttpServer server = serve(contentType, bytes);
        try {
            HttpTransport transport = newTransport(server);
            try {
                assertEquals(expected, oneRequest(transport),
                        "正常大小响应必须逐字不变(UTF-8 多字节 / SSE 分派路径均不回归)");
            } finally {
                transport.close();
            }
        } finally {
            server.stop(0);
        }
    }

    private static HttpTransport newTransport(HttpServer server) {
        return new HttpTransport("http://127.0.0.1:" + server.getAddress().getPort() + "/mcp", Map.of());
    }

    /** 走一次完整的 send→receiveLine(首次请求会触发 probeAndSend → rawPost)。 */
    private static String oneRequest(HttpTransport transport) throws IOException {
        transport.send(REQUEST);
        return transport.receiveLine();
    }

    private static HttpServer serve(String contentType, byte[] body) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/mcp", ex -> handle(ex, contentType, body));
        server.start();
        return server;
    }

    private static void handle(HttpExchange ex, String contentType, byte[] body) throws IOException {
        ex.getRequestBody().readAllBytes(); // 先排空请求体,避免连接复用被残留字节干扰
        ex.getResponseHeaders().set("Content-Type", contentType);
        ex.sendResponseHeaders(200, body.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(body);
        }
    }
}
