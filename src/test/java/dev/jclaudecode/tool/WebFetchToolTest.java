package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import dev.jclaudecode.testing.TestHttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WebFetch 工具(notes/375,阶段十 G57):
 * HTML 粗提取(剥 script/style/标签、实体解码、标题)、纯文本直通、
 * 非 2xx 可读报错、scheme 校验、maxChars 截断。本地 HttpServer 全链路。
 */
@ResourceLock(Resources.SYSTEM_PROPERTIES)
class WebFetchToolTest {

    private static TestHttpServer server;
    private static String base;

    @BeforeAll
    static void start() throws IOException {
        server = TestHttpServer.start();
        base = server.base();
        server.text("/html", 200, "text/html; charset=utf-8",
                "<html><head><title>测试页 &amp; 说明</title>"
                        + "<script>var x = 'should-not-appear';</script>"
                        + "<style>.a { color: red; }</style></head>"
                        + "<body><h1>标题一</h1><p>第一段 &lt;含实体&gt; — 中文</p>"
                        + "<p>第二段</p></body></html>");
        server.text("/plain", 200, "text/plain; charset=utf-8", "plain-text-body");
        server.text("/missing", 404, "text/plain", "no such page");
        server.text("/empty", 200, "text/html", "<html><body></body></html>");
        server.text("/long", 200, "text/plain", "L".repeat(400) + "TAIL-374");
        // R502:重定向逐跳手动跟随的验证靶点(NEVER 策略下工具自己处理 30x)
        server.redirect("/jump", base + "/plain");
    }

    @AfterAll
    static void stop() {
        if (server != null) {
            server.close();
        }
    }

    @BeforeEach
    void allowPrivateForLocalServer() {
        // 本地 HttpServer 就是环回地址 —— 除 SSRF 边界用例(自行清掉该属性)外一律显式放行
        System.setProperty("jcc.webfetch.allowPrivate", "1");
    }

    @AfterEach
    void clearAllowFlag() {
        System.clearProperty("jcc.webfetch.allowPrivate");
    }

    private static WebFetchTool tool() {
        return new WebFetchTool(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5)).build());
    }

    private static ToolResult fetch(String url) throws Exception {
        return tool().invoke(new ToolContext(Path.of("").toAbsolutePath()),
                JsonNodeFactory.instance.objectNode().put("url", url));
    }

    @Test
    void htmlIsExtractedToReadableText() throws Exception {
        ToolResult result = fetch(base + "/html");
        String content = result.content();
        assertTrue(content.contains("标题: 测试页 & 说明"), "title 提取+实体解码: " + content);
        assertTrue(content.contains("标题一"), "正文保留");
        assertTrue(content.contains("第一段 <含实体> — 中文"), "实体解码: " + content);
        assertTrue(content.contains("第二段"));
        assertFalse(content.contains("should-not-appear"), "script 必须剥掉");
        assertFalse(content.contains("color: red"), "style 必须剥掉");
        assertFalse(content.contains("<p>"), "标签必须剥掉");
    }

    @Test
    void plainTextPassesThrough() throws Exception {
        ToolResult result = fetch(base + "/plain");
        assertTrue(result.content().contains("plain-text-body"));
    }

    @Test
    void non2xxIsReadableToolError() {
        ToolException ex = assertThrows(ToolException.class, () -> fetch(base + "/missing"));
        assertTrue(ex.getMessage().contains("HTTP 404"));
        assertTrue(ex.getMessage().contains("no such page"), "错误应带响应体片段");
    }

    @Test
    void nonHttpSchemeRejected() {
        ToolException ex = assertThrows(ToolException.class,
                () -> fetch("file:///c:/windows/system32/config"));
        assertTrue(ex.getMessage().contains("http"), ex.getMessage());
    }

    @Test
    void emptyPageGetsReadableError() {
        ToolException ex = assertThrows(ToolException.class, () -> fetch(base + "/empty"));
        assertTrue(ex.getMessage().contains("无可提取正文"), ex.getMessage());
    }

    @Test
    void maxCharsTruncatesWithMarker() throws Exception {
        // maxChars 有 200 的下限(防无意义的微型抓取),用长正文验证截断
        ToolResult result = tool().invoke(new ToolContext(Path.of("").toAbsolutePath()),
                JsonNodeFactory.instance.objectNode()
                        .put("url", base + "/long")
                        .put("maxChars", 200));
        String content = result.content();
        assertTrue(content.contains("超长已截断"), content);
        assertFalse(content.contains("TAIL-374"), "截断点之后的内容不得出现");
    }

    // ---- R502:SSRF 边界(候选池 #2)----

    @Test
    void loopbackBlockedByDefaultWithoutAllowFlag() {
        // 清掉 @BeforeEach 的放行属性,回到生产默认态:环回地址必须拒绝
        System.clearProperty("jcc.webfetch.allowPrivate");
        ToolException ex = assertThrows(ToolException.class, () -> fetch(base + "/plain"));
        assertTrue(ex.getMessage().contains("内网"), ex.getMessage());
        assertTrue(ex.getMessage().contains("jcc.webfetch.allowPrivate"), "错误应指路放行开关: " + ex.getMessage());
    }

    @Test
    void metadataEndpointBlockedByDefault() {
        // 云元数据端点是最常被试探的 SSRF 目标;字面量 IP 不走 DNS,离线可测
        System.clearProperty("jcc.webfetch.allowPrivate");
        ToolException ex = assertThrows(ToolException.class,
                () -> fetch("http://169.254.169.254/latest/meta-data/"));
        assertTrue(ex.getMessage().contains("169.254.169.254"), ex.getMessage());
    }

    @Test
    void redirectFollowedHopByHopWithinSameHost() throws Exception {
        // NEVER 策略 + 工具内手动跟随:302 → /plain,正常拿到目标内容
        ToolResult result = fetch(base + "/jump");
        assertTrue(result.content().contains("plain-text-body"),
                "手动跟随重定向后应拿到目标内容: " + result.content());
        assertTrue(result.content().contains("来源: " + base + "/plain"),
                "来源应显示重定向后的最终地址: " + result.content());
    }

    @Test
    void restrictedAddressBoundariesAreExact() throws Exception {
        // R541(P1-2)：CGNAT 100.64.0.0/10 的位判断写错（(b[1]&0xC0)==128 实际判的是
        // 100.128–191）—— 既没挡住 Tailscale/运营商 NAT 默认池，又误拦了公网段。
        // 旧测试只测了 169.254 与 allowPrivate，于是网段位错永远测不出 —— 本用例是
        // 纯函数、零网络，能直接钉住每个边界。
        assertTrue(WebFetchTool.isRestrictedAddress(java.net.InetAddress.getByName("100.64.1.2")), "CGNAT 起点");
        assertTrue(WebFetchTool.isRestrictedAddress(java.net.InetAddress.getByName("100.127.255.255")), "CGNAT 终点");
        assertFalse(WebFetchTool.isRestrictedAddress(java.net.InetAddress.getByName("100.128.1.1")), "公网段不得误拦");
        assertFalse(WebFetchTool.isRestrictedAddress(java.net.InetAddress.getByName("100.63.1.1")), "前一段不得误拦");
        assertFalse(WebFetchTool.isRestrictedAddress(java.net.InetAddress.getByName("8.8.8.8")));
        assertTrue(WebFetchTool.isRestrictedAddress(java.net.InetAddress.getByName("127.0.0.1")));
        assertTrue(WebFetchTool.isRestrictedAddress(java.net.InetAddress.getByName("169.254.1.1")));
        assertTrue(WebFetchTool.isRestrictedAddress(java.net.InetAddress.getByName("10.0.0.1")));
        assertTrue(WebFetchTool.isRestrictedAddress(java.net.InetAddress.getByName("::1")), "IPv6 环回");
        assertTrue(WebFetchTool.isRestrictedAddress(java.net.InetAddress.getByName("fc00::1")), "IPv6 ULA");
    }
}
