package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import dev.jclaudecode.testing.TestHttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R467-468:WebSearch 解析逻辑与 HTTP 调用测试（本地 HttpServer，不联网）。
 * 真网端到端留给用户验证(端点可配,默认 DuckDuckGo HTML 版);第 28 批补覆盖
 * query 校验 / 非 200 / 空结果 / 正常结果格式化 / 空闲超时 / 畸形跳转兜底。
 */
class WebSearchToolTest {

    private static final String SAMPLE = """
            <div class="result">
            <h2><a rel="nofollow" class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2Fa&amp;rut=x">Example &amp; Title</a></h2>
            <a class="result__snippet" href="#">First <b>snippet</b> text</a>
            </div>
            <div class="result">
            <h2><a rel="nofollow" class="result__a" href="https://direct.example.com/b">Direct Link</a></h2>
            <a class="result__snippet" href="#">Second snippet</a>
            </div>
            """;

    @TempDir
    Path dir;

    private static HttpClient client() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    private ToolResult search(WebSearchTool tool, String query) throws Exception {
        return tool.invoke(new ToolContext(dir),
                JsonNodeFactory.instance.objectNode().put("query", query));
    }

    @Test
    void parsesTitlesUrlsAndSnippets() {
        List<String[]> results = WebSearchTool.parseResults(SAMPLE);

        assertEquals(2, results.size());
        assertEquals("Example & Title", results.get(0)[0], "标题应剥标签并解码实体");
        assertEquals("https://example.com/a", results.get(0)[1], "uddg 参数应解码为真实 URL");
        assertTrue(results.get(0)[2].contains("First snippet text"),
                "摘要应剥标签: " + results.get(0)[2]);
        assertEquals("https://direct.example.com/b", results.get(1)[1],
                "非跳转形态的链接原样保留");
    }

    @Test
    void emptyOrForeignHtmlYieldsNoResults() {
        assertTrue(WebSearchTool.parseResults("<html><body>完全无关的页面</body></html>").isEmpty(),
                "解析不出结构化结果应如实返回空");
        assertTrue(WebSearchTool.parseResults("").isEmpty());
    }

    @Test
    void malformedRedirectAndMissingSnippetFallBack() {
        List<String[]> results = WebSearchTool.parseResults(
                "<a class=\"result__a\" href=\"//duckduckgo.com/l/?uddg=%E0%A4%A\">Bad</a>");

        assertEquals(1, results.size());
        assertEquals("//duckduckgo.com/l/?uddg=%E0%A4%A", results.get(0)[1],
                "uddg 解码失败应原样返回 href");
        assertEquals("", results.get(0)[2], "缺摘要时补空串而不是错位");
    }

    @Test
    void endpointIsConfigurable() {
        // 默认端点(未设 env 时);env 分支不可注入(JVM 只读),语义由 endpoint() 实现保证
        String endpoint = WebSearchTool.endpoint();
        assertTrue(endpoint.startsWith("http"), "端点应为 http(s) URL: " + endpoint);
        assertTrue(endpoint.contains("="), "默认端点应带 query 参数占位: " + endpoint);
    }

    @Test
    void endpointSelectionFallsBackOnNullOrBlankAndHonorsOverride() {
        String fallback = WebSearchTool.endpoint(null);
        assertEquals(fallback, WebSearchTool.endpoint(""));
        assertEquals(fallback, WebSearchTool.endpoint("   "));
        assertTrue(fallback.contains("duckduckgo"), fallback);
        assertEquals("https://search.example/s?q=", WebSearchTool.endpoint("https://search.example/s?q="),
                "非空 env 应原样作为端点");
    }

    @Test
    void specExposesRequiredQueryParameter() {
        ToolSpec spec = new WebSearchTool(client(), "http://127.0.0.1:1/q=").spec();
        assertEquals(WebSearchTool.NAME, spec.name());
        assertEquals("object", spec.parameters().path("type").asText());
        assertEquals("query", spec.parameters().path("required").get(0).asText());
        assertEquals("string", spec.parameters().path("properties").path("query").path("type").asText());
        assertTrue(spec.description().contains("JCC_WEBSEARCH_BASE_URL"), spec.description());
    }

    @Test
    void parseResultsCapsAtMaxResultsAndKeepsOrder() {
        StringBuilder html = new StringBuilder();
        for (int i = 1; i <= WebSearchTool.MAX_RESULTS + 3; i++) {
            html.append("<a class=\"result__a\" href=\"https://example.com/").append(i)
                    .append("\">T").append(i).append("</a>")
                    .append("<a class=\"result__snippet\">S").append(i).append("</a>");
        }
        List<String[]> results = WebSearchTool.parseResults(html.toString());

        assertEquals(WebSearchTool.MAX_RESULTS, results.size(), "结果条数应封顶 MAX_RESULTS");
        assertEquals("T1", results.get(0)[0]);
        assertEquals("S1", results.get(0)[2]);
        int last = WebSearchTool.MAX_RESULTS - 1;
        assertEquals("T" + WebSearchTool.MAX_RESULTS, results.get(last)[0]);
        assertEquals("S" + WebSearchTool.MAX_RESULTS, results.get(last)[2]);
    }

    @Test
    void interruptedSendRestoresFlagAndWrapsAsIOException() {
        Thread.currentThread().interrupt();
        try {
            IOException ex = assertThrows(IOException.class,
                    () -> search(new WebSearchTool(client(), "http://127.0.0.1:1/never?q="), "x"));
            assertTrue(ex.getMessage().contains("搜索被中断"), ex.getMessage());
            assertTrue(Thread.currentThread().isInterrupted(), "应恢复中断标记");
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void successfulSearchBuildsOutputAndSendsEncodedQuery() throws Exception {
        AtomicReference<String> rawQuery = new AtomicReference<>();
        AtomicReference<String> userAgent = new AtomicReference<>();
        try (TestHttpServer server = TestHttpServer.start()) {
            server.context("/search", ex -> {
                rawQuery.set(ex.getRequestURI().getRawQuery());
                userAgent.set(ex.getRequestHeaders().getFirst("User-Agent"));
                byte[] body = SAMPLE.getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
                ex.sendResponseHeaders(200, body.length);
                try (var os = ex.getResponseBody()) {
                    os.write(body);
                }
            });

            ToolResult result = search(new WebSearchTool(client(), server.url("/search?q=")), "java 21");
            String out = result.content();

            assertTrue(out.startsWith("搜索 \"java 21\" 的结果(前 2 条):"), out);
            assertTrue(out.contains("1. Example & Title\n   https://example.com/a\n   First snippet text"), out);
            assertTrue(out.contains("2. Direct Link\n   https://direct.example.com/b\n   Second snippet"), out);
            assertEquals("q=java+21", rawQuery.get(), "query 应 URL 编码后拼到端点");
            assertEquals("jcc-websearch/0.7", userAgent.get(), "应带 WebSearch UA");
        }
    }

    @Test
    void emptyQueryRejectedBeforeNetwork() {
        ToolException ex = assertThrows(ToolException.class,
                () -> search(new WebSearchTool(client(), "http://127.0.0.1:1/never?q="), "   "));
        assertTrue(ex.getMessage().contains("query 不能为空"), ex.getMessage());
    }

    @Test
    void non200ReportsStatusAndConfiguredEndpoint() throws Exception {
        try (TestHttpServer server = TestHttpServer.start()) {
            server.text("/fail", 503, "service unavailable");
            String base = server.url("/fail?q=");
            ToolException ex = assertThrows(ToolException.class,
                    () -> search(new WebSearchTool(client(), base), "x"));
            assertTrue(ex.getMessage().contains("HTTP 503"), ex.getMessage());
            assertTrue(ex.getMessage().contains(base), "错误应带实际端点: " + ex.getMessage());
            assertTrue(ex.getMessage().contains("JCC_WEBSEARCH_BASE_URL"), ex.getMessage());
        }
    }

    @Test
    void unparseablePageReportsNoStructuredResults() throws Exception {
        try (TestHttpServer server = TestHttpServer.start()) {
            server.text("/empty", 200, "text/html; charset=utf-8",
                    "<html><body>nothing useful here</body></html>");
            ToolResult result = search(new WebSearchTool(client(), server.url("/empty?q=")), "x");
            assertTrue(result.content().contains("无结构化搜索结果"), result.content());
        }
    }

    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void stalledResponseBodyHitsIdleWatchdogWithReadableError() throws Exception {
        String key = "jcc.api.idle.timeout.ms";
        String previous = System.getProperty(key);
        CountDownLatch release = new CountDownLatch(1);
        TestHttpServer server = TestHttpServer.start();
        try {
            server.context("/stall", ex -> {
                ex.getResponseHeaders().set("Content-Type", "text/html");
                ex.sendResponseHeaders(200, 0);
                ex.getResponseBody().write("<html>partial".getBytes(StandardCharsets.UTF_8));
                ex.getResponseBody().flush();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                ex.close();
            });
            System.setProperty(key, "250");
            long start = System.nanoTime();
            ToolException ex = assertThrows(ToolException.class,
                    () -> search(new WebSearchTool(client(), server.url("/stall?q=")), "x"));
            long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
            assertTrue(ex.getMessage().contains("搜索响应中断"), ex.getMessage());
            assertTrue(ex.getMessage().contains("250ms"), ex.getMessage());
            assertTrue(elapsedMs < 3_000, "空闲看门狗应有界返回，实际 " + elapsedMs + "ms");
        } finally {
            if (previous == null) {
                System.clearProperty(key);
            } else {
                System.setProperty(key, previous);
            }
            release.countDown();
            server.close();
        }
    }
}