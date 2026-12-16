package dev.jclaudecode.net;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link BoundedBodyHandlers} 的抽象级验收(与 HttpTransportBoundedResponseTest 的契约级
 * 验收互补):本类直接注入<b>计数 InputStream</b>,确定性证明"底层真实读取有界",
 * 不依赖 GC 时机的内存采样,也不依赖生产代码自报的字节数。
 *
 * <p><b>为什么这层测试不可省</b>:集成测试里"已读取字节数"来自异常消息(生产代码自报),
 * 若实现谎报就测不出;这里用 {@link CountingInputStream} 记录 {@link InputStream#read}
 * 真实返回的字节总量,断言它 {@code <=} 上限 + 1,才是"停止读取"的硬证据 ——
 * 若有人把实现改回"先 readAllBytes 再判断",计数会等于整份超限响应,当场红。
 */
class BoundedBodyHandlersTest {

    private static final long LIMIT = 4096L;

    // ---- 有界读取核心:readBounded + 可判定标记 ----

    @Test
    void oversizedStreamStopsAtLimitPlusOneAndCarriesTypedMarker() {
        byte[] big = filled((int) (LIMIT * 16), (byte) 'A'); // 远大于上限
        CountingInputStream in = new CountingInputStream(big);

        UncheckedIOException ex = assertThrows(UncheckedIOException.class,
                () -> BoundedBodyHandlers.readBounded(in, LIMIT, StandardCharsets.UTF_8));
        ResponseBodyTooLargeException marker = assertInstanceOf(
                ResponseBodyTooLargeException.class, ex.getCause(),
                "cause 必须是可判定的超限标记,不能是裸 IOException");
        assertEquals(LIMIT + 1, marker.bytesRead(), "触顶时恰好多读一个字节用于精确判定");
        assertEquals(LIMIT, marker.maxBytes());
        assertTrue(marker.getMessage().contains("已读取=" + (LIMIT + 1)), marker.getMessage());
        assertTrue(marker.getMessage().contains("上限=" + LIMIT), marker.getMessage());

        // 确定性"有界":底层真实读取量,而非生产代码自报。全量入堆的实现这里会等于 big.length。
        assertTrue(in.totalRead <= LIMIT + 1,
                "底层真实读取字节数必须 <= 上限+1,实际 " + in.totalRead
                        + ";若约等于 " + big.length + " 说明是 readAllBytes 全量入堆后再判断");
    }

    @Test
    void exactLimitStreamIsReturnedByteForByte() {
        String text = "A".repeat((int) LIMIT); // 恰好 LIMIT 个 ASCII 字节
        byte[] exact = text.getBytes(StandardCharsets.UTF_8);
        assertEquals(LIMIT, exact.length);
        CountingInputStream in = new CountingInputStream(exact);

        assertEquals(text, BoundedBodyHandlers.readBounded(in, LIMIT, StandardCharsets.UTF_8),
                "恰好等于上限是合法响应,不得误判为超限(边界不能外推)");
        assertEquals(LIMIT, in.totalRead, "恰好读满即 EOF,不应多读");
    }

    @Test
    void oneByteOverLimitThrows() {
        CountingInputStream in = new CountingInputStream(filled((int) (LIMIT + 1), (byte) 'B'));
        assertThrows(UncheckedIOException.class,
                () -> BoundedBodyHandlers.readBounded(in, LIMIT, StandardCharsets.UTF_8),
                "只超 1 字节也必须判超限,不留模糊空间");
        assertEquals(LIMIT + 1, in.totalRead);
    }

    @Test
    void utf8MultibyteSmallBodyIsIntact() {
        String text = "逐字-é中-café-汉字-OK"; // 含 2/3 字节 UTF-8 字符
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        assertTrue(bytes.length < LIMIT);
        CountingInputStream in = new CountingInputStream(bytes);

        assertEquals(text, BoundedBodyHandlers.readBounded(in, LIMIT, StandardCharsets.UTF_8),
                "按字节封顶、按 UTF-8 解码,正常响应逐字不变");
        assertEquals(bytes.length, in.totalRead, "字节数而非字符数参与封顶");
    }

    // ---- 系统属性接缝 ----

    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void maxBytesPropertySeamIsReadPerCall() {
        String key = BoundedBodyHandlers.MAX_BYTES_PROPERTY;
        String prev = System.getProperty(key);
        try {
            System.setProperty(key, "12345");
            assertEquals(12345L, BoundedBodyHandlers.maxBytes());
            System.setProperty(key, "678");
            assertEquals(678L, BoundedBodyHandlers.maxBytes(),
                    "每次调用都重新读,不能缓存进 static final(否则测试注入顺序一乱即假绿)");
        } finally {
            restore(key, prev);
        }
    }

    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void illegalPropertyFallsBackToDefault() {
        String key = BoundedBodyHandlers.MAX_BYTES_PROPERTY;
        String prev = System.getProperty(key);
        try {
            for (String raw : new String[]{"abc", "0", "-1", "12x", "  "}) {
                System.setProperty(key, raw);
                assertEquals(BoundedBodyHandlers.DEFAULT_MAX_BYTES, BoundedBodyHandlers.maxBytes(),
                        "非法值 " + raw + " 应回退默认,不因配置拼错而崩");
            }
        } finally {
            restore(key, prev);
        }
    }

    /**
     * 批次 7 附录 B 发现 1(P1):maxBytes = Long.MAX_VALUE 时 {@code maxBytes + 1L} 溢出为
     * Long.MIN_VALUE,钳位后 cap = 0,readNBytes(0) 返回空数组 —— 任何正常响应都被静默
     * 吞成空串,不抛不告警。运维为"关闭限流"设一个超大上限是很自然的操作,必须守住。
     */
    @Test
    void maxValueLimitDoesNotSilentlyReturnEmptyBody() {
        byte[] body = "{\"ok\":true,\"msg\":\"你好\"}".getBytes(StandardCharsets.UTF_8);
        String text = BoundedBodyHandlers.readBounded(
                new ByteArrayInputStream(body), Long.MAX_VALUE, StandardCharsets.UTF_8);
        assertEquals(new String(body, StandardCharsets.UTF_8), text,
                "超大上限下正常响应必须逐字返回,不能静默变空串");
    }

    @Test
    void limitNearIntegerMaxValueDoesNotSilentlyReturnEmptyBody() {
        byte[] body = "small".getBytes(StandardCharsets.UTF_8);
        String text = BoundedBodyHandlers.readBounded(
                new ByteArrayInputStream(body), Integer.MAX_VALUE - 1L, StandardCharsets.UTF_8);
        assertEquals("small", text, "接近 int 上限的配置也不得溢出");
    }

    @Test
    void ofStringRejectsNonPositiveMaxBytesAndNullCharset() {
        assertThrows(IllegalArgumentException.class, () -> BoundedBodyHandlers.ofString(0));
        assertThrows(IllegalArgumentException.class, () -> BoundedBodyHandlers.ofString(-1));
        assertThrows(NullPointerException.class,
                () -> BoundedBodyHandlers.ofString(LIMIT, null));
    }

    // ---- readStringWithIdleTimeout（2026-11-27 新增出口，批次 9 补直接单测） ----

    /** 正常读完：逐字返回 UTF-8 文本，并关闭底层响应流（否则连接不会归还连接池）。 */
    @Test
    void idleGuardedReadReturnsBodyAndClosesUnderlyingStream() throws Exception {
        String body = "{\"ok\":true,\"text\":\"逐字-é中\"}";
        ClosingProbeStream in = new ClosingProbeStream(body.getBytes(StandardCharsets.UTF_8));
        assertEquals(body, BoundedBodyHandlers.readStringWithIdleTimeout(in, 5_000),
                "空闲看门狗启用时正常响应必须逐字返回");
        assertTrue(in.closed, "读完必须关闭底层响应流（readBounded 的 try(in)）");
    }

    /** idleMillis<=0 与 IdleGuard 同口径：关闭看门狗，只保留字节上限，流仍要关闭。 */
    @Test
    void idleGuardedReadWithNonPositiveIdleDisablesWatchdog() throws Exception {
        ClosingProbeStream in = new ClosingProbeStream("plain".getBytes(StandardCharsets.UTF_8));
        assertEquals("plain", BoundedBodyHandlers.readStringWithIdleTimeout(in, 0),
                "idle<=0 表示不启用看门狗，不得因此改变正常读取结果");
        assertTrue(in.closed, "关闭看门狗不影响流的关闭责任");
    }

    /**
     * 超限时保留可判定标记：异常必须直接是 {@link ResponseBodyTooLargeException}，
     * 不能因为走了「空闲看门狗」分支被改写成普通超时 IOException；提前退出也要关流。
     */
    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void idleGuardedReadKeepsTypedMarkerWhenBodyTooLarge() {
        String key = BoundedBodyHandlers.MAX_BYTES_PROPERTY;
        String prev = System.getProperty(key);
        try {
            System.setProperty(key, "16");
            ClosingProbeStream in = new ClosingProbeStream(filled(1024, (byte) 'A'));
            IOException ex = assertThrows(IOException.class,
                    () -> BoundedBodyHandlers.readStringWithIdleTimeout(in, 5_000));
            ResponseBodyTooLargeException marker = assertInstanceOf(ResponseBodyTooLargeException.class, ex,
                    "超限异常必须是可判定标记本身,不能被空闲超时翻译吞掉: " + ex);
            assertEquals(16, marker.maxBytes());
            assertTrue(in.closed, "超限提前退出也必须关流");
        } finally {
            restore(key, prev);
        }
    }

    /** 服务端发完一半后停住：看门狗从外部关流，阻塞中的读被唤醒并报可读的「空闲超时」。 */
    @Test
    void idleGuardedReadTurnsIdleCloseIntoReadableTimeout() {
        BlockingStream in = new BlockingStream();
        IOException ex = assertThrows(IOException.class,
                () -> BoundedBodyHandlers.readStringWithIdleTimeout(in, 50));
        assertTrue(ex.getMessage().contains("响应体空闲超时"), ex.getMessage());
        assertTrue(ex.getMessage().contains("50ms"), ex.getMessage());
    }

    // ---- BodyHandler 端到端:正常产出 String / 超限 send 抛顶层 IOException 且 cause 带标记 ----

    @Test
    void bodyHandlerProducesFullStringForNormalResponse() throws Exception {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":\"正常-é中\"}";
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        HttpServer server = serve("application/json", bytes);
        try {
            HttpResponse<String> resp = HttpClient.newHttpClient().send(request(server),
                    BoundedBodyHandlers.ofString(LIMIT));
            assertEquals(200, resp.statusCode());
            assertEquals(body, resp.body(), "正常响应必须逐字可用,HttpResponse<String> 类型不变");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void bodyHandlerThrowsIOExceptionCarryingTypedCauseOnOversizedResponse() throws Exception {
        byte[] big = filled((int) (LIMIT * 16), (byte) 'A');
        HttpServer server = serve("application/json", big);
        try {
            IOException ex = assertThrows(IOException.class,
                    () -> HttpClient.newHttpClient().send(request(server), BoundedBodyHandlers.ofString(LIMIT)),
                    "mapper 抛出的异常必须被 send 解包成顶层 IOException(落在 rawPost 的 throws 上)");
            ResponseBodyTooLargeException marker = findMarker(ex);
            assertNotNull(marker, "cause 链里必须能找到可判定的超限标记: " + describeChain(ex));
            assertEquals(LIMIT + 1, marker.bytesRead());
            assertEquals(LIMIT, marker.maxBytes());
        } finally {
            server.stop(0);
        }
    }

    // ---- helpers ----

    private static ResponseBodyTooLargeException findMarker(Throwable t) {
        Throwable c = t;
        while (c != null) {
            if (c instanceof ResponseBodyTooLargeException e) {
                return e;
            }
            c = c.getCause();
        }
        return null;
    }

    private static String describeChain(Throwable t) {
        StringBuilder sb = new StringBuilder();
        for (Throwable c = t; c != null; c = c.getCause()) {
            sb.append(c.getClass().getName()).append(" -> ");
        }
        return sb.toString();
    }

    private static void restore(String key, String prev) {
        if (prev == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, prev);
        }
    }

    private static byte[] filled(int size, byte v) {
        byte[] b = new byte[size];
        Arrays.fill(b, v);
        return b;
    }

    private static HttpServer serve(String contentType, byte[] body) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/x", ex -> {
            ex.getRequestBody().readAllBytes();
            ex.getResponseHeaders().set("Content-Type", contentType);
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        return server;
    }

    private static HttpRequest request(HttpServer server) {
        return HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/x"))
                .GET().build();
    }

    /** 记录是否被 close() 的字节流探针（验证「方法负责关流」的契约）。 */
    private static final class ClosingProbeStream extends ByteArrayInputStream {
        boolean closed;

        ClosingProbeStream(byte[] data) {
            super(data);
        }

        @Override
        public void close() throws IOException {
            closed = true;
            super.close();
        }
    }

    /** 一直阻塞到被 close() 唤醒的流：模拟「服务端发完响应头后停住不再发字节」。 */
    private static final class BlockingStream extends InputStream {
        private final java.util.concurrent.CountDownLatch closed = new java.util.concurrent.CountDownLatch(1);

        @Override
        public int read() throws IOException {
            awaitClose();
            throw new IOException("stream closed");
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            awaitClose();
            throw new IOException("stream closed");
        }

        private void awaitClose() throws IOException {
            try {
                closed.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted", e);
            }
        }

        @Override
        public void close() {
            closed.countDown();
        }
    }

    /** 记录底层 read 真实返回字节总量的 InputStream,用于确定性断言"读取有界"。 */
    private static final class CountingInputStream extends InputStream {
        private final byte[] data;
        private int pos;
        int totalRead;

        CountingInputStream(byte[] data) {
            this.data = data;
        }

        @Override
        public int read() {
            if (pos >= data.length) {
                return -1;
            }
            totalRead++;
            return data[pos++] & 0xFF;
        }

        @Override
        public int read(byte[] b, int off, int len) {
            if (len == 0) {
                return 0;
            }
            if (pos >= data.length) {
                return -1;
            }
            int n = Math.min(len, data.length - pos);
            System.arraycopy(data, pos, b, off, n);
            pos += n;
            totalRead += n;
            return n;
        }
    }
}
