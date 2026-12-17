package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import dev.jclaudecode.testing.TestHttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.net.InetAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 33 批：WebFetchTool 契约与边界补测。
 *
 * <p>此前定向 PIT 97 变异仅 53 killed（55%）/ 强度 60%：重定向边界、实体解码、
 * 纯文本不误剥、空闲看门狗、maxChars 等值边界、allowPrivate 属性值、线程中断均无判别断言。
 * 全部本地 HttpServer + 真实静态函数，不联网、不 mock。
 */
@ResourceLock(Resources.SYSTEM_PROPERTIES)
class WebFetchToolContractTest {

    private static final String KEY_ALLOW = "jcc.webfetch.allowPrivate";
    private static final String KEY_IDLE = "jcc.api.idle.timeout.ms";
    private String previousAllow;

    @BeforeEach
    void allowPrivate() {
        previousAllow = System.getProperty(KEY_ALLOW);
        System.setProperty(KEY_ALLOW, "1");
    }

    @AfterEach
    void restoreAllow() {
        if (previousAllow == null) {
            System.clearProperty(KEY_ALLOW);
        } else {
            System.setProperty(KEY_ALLOW, previousAllow);
        }
    }

    private static HttpClient client() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    private static ToolResult fetch(String url) throws Exception {
        return new WebFetchTool(client()).invoke(new ToolContext(Path.of("").toAbsolutePath()),
                JsonNodeFactory.instance.objectNode().put("url", url));
    }

    @Test
    void specExposesUrlAndOptionalMaxChars() {
        ToolSpec spec = new WebFetchTool(client()).spec();
        assertEquals("WebFetch", spec.name());
        assertEquals("object", spec.parameters().path("type").asText());
        assertEquals("url", spec.parameters().path("required").get(0).asText());
        assertEquals("string", spec.parameters().path("properties").path("url").path("type").asText());
        assertEquals("integer", spec.parameters().path("properties").path("maxChars").path("type").asText());
        assertTrue(spec.description().contains("http/https"), spec.description());
        assertFalse(spec.readOnly(), "出网边界默认 ASK");
    }

    @Test
    void blankUrlAndMissingSchemeRejected() {
        ToolException blank = assertThrows(ToolException.class, () -> fetch("   "));
        assertEquals("url 不能为空。", blank.getMessage());

        ToolException noScheme = assertThrows(ToolException.class, () -> fetch("example.com/x"));
        assertTrue(noScheme.getMessage().contains("仅支持 http/https"), noScheme.getMessage());
        assertTrue(noScheme.getMessage().contains("(无 scheme)"), noScheme.getMessage());
    }

    @Test
    void plainTextContentIsNotTreatedAsHtml() throws Exception {
        try (TestHttpServer server = TestHttpServer.start()) {
            server.text("/plain", 200, "text/plain; charset=utf-8", "raw <b>tag</b> &amp; stay");
            ToolResult result = fetch(server.url("/plain"));

            assertTrue(result.content().contains("raw <b>tag</b> &amp; stay"),
                    "text/plain 不得剥标签或解码实体: " + result.content());
            assertFalse(result.content().contains("标题:"), "纯文本不应有 HTML 标题行");
            assertTrue(result.content().startsWith("来源: "), result.content());
        }
    }

    @Test
    void redirect300IsFollowed() throws Exception {
        try (TestHttpServer server = TestHttpServer.start()) {
            server.text("/target", 200, "text/plain; charset=utf-8", "target-300");
            server.context("/r300", ex -> {
                ex.getResponseHeaders().set("Location", "/target");
                ex.sendResponseHeaders(300, -1);
                ex.close();
            });
            ToolResult result = fetch(server.url("/r300"));
            assertTrue(result.content().contains("target-300"), result.content());
            assertTrue(result.content().contains("来源: " + server.url("/target")), result.content());
        }
    }

    @Test
    void redirectLoopStopsAtMaxRedirects() throws Exception {
        try (TestHttpServer server = TestHttpServer.start()) {
            server.context("/loop", ex -> {
                ex.getResponseHeaders().set("Location", "/loop");
                ex.sendResponseHeaders(302, -1);
                ex.close();
            });
            ToolException ex = assertThrows(ToolException.class, () -> fetch(server.url("/loop")));
            assertTrue(ex.getMessage().contains("重定向次数超过上限(5 跳)"), ex.getMessage());
            assertTrue(ex.getMessage().contains(server.url("/loop")), ex.getMessage());
        }
    }

    @Test
    void redirectWithoutLocationFailsWithReadableError() throws Exception {
        try (TestHttpServer server = TestHttpServer.start()) {
            server.context("/noloc", ex -> {
                ex.sendResponseHeaders(302, -1);
                ex.close();
            });
            ToolException ex = assertThrows(ToolException.class, () -> fetch(server.url("/noloc")));
            assertTrue(ex.getMessage().contains("重定向缺少 Location 头"), ex.getMessage());

            server.context("/blankloc", exchange -> {
                exchange.getResponseHeaders().set("Location", "   ");
                exchange.sendResponseHeaders(302, -1);
                exchange.close();
            });
            ToolException blank = assertThrows(ToolException.class, () -> fetch(server.url("/blankloc")));
            assertTrue(blank.getMessage().contains("重定向缺少 Location 头"), blank.getMessage());
        }
    }

    @Test
    void redirect400WithLocationIsStillHttpErrorNotFollowed() throws Exception {
        try (TestHttpServer server = TestHttpServer.start()) {
            server.text("/target", 200, "text/plain; charset=utf-8", "should-not-follow");
            server.context("/err400", ex -> {
                ex.getResponseHeaders().set("Location", "/target");
                ex.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
                byte[] body = "bad400".getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(400, body.length);
                try (var os = ex.getResponseBody()) {
                    os.write(body);
                }
            });
            ToolException ex = assertThrows(ToolException.class, () -> fetch(server.url("/err400")));
            assertTrue(ex.getMessage().contains("HTTP 400"), ex.getMessage());
            assertTrue(ex.getMessage().contains("bad400"), ex.getMessage());
            assertFalse(ex.getMessage().contains("should-not-follow"), ex.getMessage());
        }
    }

    @Test
    void htmlWithBlankTitleOmitsTitleLine() throws Exception {
        try (TestHttpServer server = TestHttpServer.start()) {
            server.text("/blanktitle", 200, "text/html; charset=utf-8",
                    "<html><head><title>   </title></head><body><p>body-text</p></body></html>");
            ToolResult result = fetch(server.url("/blanktitle"));
            assertTrue(result.content().contains("body-text"), result.content());
            assertFalse(result.content().contains("标题:"),
                    "空白 title 不应输出标题行: " + result.content());
        }
    }

    @Test
    void redirectToUnsupportedSchemeRejected() throws Exception {
        try (TestHttpServer server = TestHttpServer.start()) {
            server.context("/bad", ex -> {
                ex.getResponseHeaders().set("Location", "file:///c:/x");
                ex.sendResponseHeaders(302, -1);
                ex.close();
            });
            ToolException ex = assertThrows(ToolException.class, () -> fetch(server.url("/bad")));
            assertTrue(ex.getMessage().contains("重定向到不支持的协议"), ex.getMessage());
        }
    }

    @Test
    void hostlessUrlIsRejectedWhenPrivateNotAllowed() {
        System.clearProperty(KEY_ALLOW);
        ToolException ex = assertThrows(ToolException.class, () -> fetch("http:///nohost"));
        assertTrue(ex.getMessage().contains("url 缺少主机名"), ex.getMessage());
    }

    @Test
    void allowPrivateTargetsAcceptsOnlyPropertyOne() {
        System.setProperty(KEY_ALLOW, "1");
        assertTrue(WebFetchTool.allowPrivateTargets());
        System.setProperty(KEY_ALLOW, " 1 ");
        assertTrue(WebFetchTool.allowPrivateTargets(), "属性值应 strip 后比较");
        System.setProperty(KEY_ALLOW, "0");
        assertFalse(WebFetchTool.allowPrivateTargets());
        System.setProperty(KEY_ALLOW, "true");
        assertFalse(WebFetchTool.allowPrivateTargets(), "只认 1，不是任意真值字符串");
    }

    @Test
    void allowPrivateTargetsFallsBackToEnvWhenPropertyBlank() {
        System.clearProperty(KEY_ALLOW);
        if (System.getenv("JCC_WEBFETCH_ALLOW_PRIVATE") == null) {
            assertFalse(WebFetchTool.allowPrivateTargets(),
                    "属性缺失时应回落环境变量；环境变量也未设时为 false");
        } else {
            assertEquals("1".equals(System.getenv("JCC_WEBFETCH_ALLOW_PRIVATE")),
                    WebFetchTool.allowPrivateTargets());
        }
    }

    @Test
    void interruptedSendRestoresFlagAndWrapsAsToolException() {
        Thread.currentThread().interrupt();
        try {
            ToolException ex = assertThrows(ToolException.class, () -> fetch("http://127.0.0.1:1/x"));
            assertEquals("抓取被中断。", ex.getMessage());
            assertTrue(Thread.currentThread().isInterrupted(), "应恢复中断标记");
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void bodyStallHitsIdleWatchdogForSuccessAndErrorStatus() throws Exception {
        TestHttpServer server = TestHttpServer.start();
        CountDownLatch release200 = new CountDownLatch(1);
        CountDownLatch release404 = new CountDownLatch(1);
        String previousIdle = System.getProperty(KEY_IDLE);
        try {
            registerStall(server, "/stall200", 200, release200);
            registerStall(server, "/stall404", 404, release404);
            System.setProperty(KEY_IDLE, "250");

            ToolException ok = assertThrows(ToolException.class, () -> fetch(server.url("/stall200")));
            assertTrue(ok.getMessage().contains("抓取中断"), ok.getMessage());
            assertTrue(ok.getMessage().contains("250ms"), ok.getMessage());
            release200.countDown(); // 释放单线程 HttpServer，避免下一请求等 5s

            ToolException err = assertThrows(ToolException.class, () -> fetch(server.url("/stall404")));
            assertTrue(err.getMessage().contains("抓取中断"), err.getMessage());
            assertTrue(err.getMessage().contains("250ms"), err.getMessage());
        } finally {
            if (previousIdle == null) {
                System.clearProperty(KEY_IDLE);
            } else {
                System.setProperty(KEY_IDLE, previousIdle);
            }
            release200.countDown();
            release404.countDown();
            server.close();
        }
    }

    private static void registerStall(TestHttpServer server, String path, int status,
                                      CountDownLatch release) {
        server.context(path, ex -> {
            ex.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
            ex.sendResponseHeaders(status, 0);
            try (var os = ex.getResponseBody()) {
                os.write("partial".getBytes(StandardCharsets.UTF_8));
                os.flush();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        });
    }

    @Test
    void maxCharsExactBoundaryIsNotTruncated() throws Exception {
        try (TestHttpServer server = TestHttpServer.start()) {
            String url = server.url("/exact");
            int headLen = ("来源: " + url + "\n\n").length();
            String body = "a".repeat(200 - headLen);
            server.text("/exact", 200, "text/plain; charset=utf-8", body);

            ToolResult result = new WebFetchTool(client()).invoke(
                    new ToolContext(Path.of("").toAbsolutePath()),
                    JsonNodeFactory.instance.objectNode().put("url", url).put("maxChars", 200));
            assertEquals(200, result.content().length());
            assertFalse(result.content().contains("超长已截断"),
                    "恰好等于 maxChars 不应截断: " + result.content());
        }
    }

    @Test
    void decodeEntitiesCoversNamedNumericInvalidAndWindow() {
        assertEquals("plain text", WebFetchTool.decodeEntities("plain text"),
                "不含 & 的文本应原样返回");
        assertEquals("&<>\"' \u2014\u2013\u2026\u00a9",
                WebFetchTool.decodeEntities("&amp;&lt;&gt;&quot;&apos;&nbsp;&mdash;&ndash;&hellip;&copy;"));
        assertEquals("A A B \u20ac", WebFetchTool.decodeEntities("&#65; &#x41; &#X42; &#8364;"),
                "十进制/小写与十六进制/大写字符引用");
        assertEquals("&#99999999; &#xZZ; &unknown; &amp",
                WebFetchTool.decodeEntities("&#99999999; &#xZZ; &unknown; &amp"),
                "越界码点/非法十六进制/未知实体/缺分号应原样保留");

        String beyondWindow = "&" + "a".repeat(12) + ";tail";
        assertEquals(beyondWindow, WebFetchTool.decodeEntities(beyondWindow),
                "分号超过 10 字符扫描窗口时不得当实体解码");
    }

    @Test
    void restrictedAddressIpv6UlaBoundary() throws Exception {
        assertTrue(WebFetchTool.isRestrictedAddress(InetAddress.getByName("fc00::1")), "ULA 起点");
        assertTrue(WebFetchTool.isRestrictedAddress(InetAddress.getByName("fdff::1")), "ULA 终点");
        assertFalse(WebFetchTool.isRestrictedAddress(InetAddress.getByName("fe00::1")),
                "fe00:: 不在 fc00::/7，也不属于 link-local/site-local");
    }
}