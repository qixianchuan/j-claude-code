package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

/**
 * OAuthTrigger 编排边界测试(notes/177 D1):
 * 超时路径(awaitCode 用极小 timeout)→ IOException 含"超时"。
 * 401→授权全链路依赖浏览器交互,单测不现实,留真机验证(notes/177 D3)。
 */
class OAuthTriggerTest {

    @Test
    void runTimesOutAndThrows() {
        // 极小超时(20ms):awaitCode 必超时 → IOException 含"超时"
        IOException ex = assertThrows(IOException.class,
                () -> OAuthTrigger.run("https://auth.example.com/authorize",
                        "https://auth.example.com/token", "my-client", 20L),
                "授权超时应抛 IOException");
        assertTrue(ex.getMessage().contains("超时"),
                "IOException 应含'超时'(notes/177 D1): " + ex.getMessage());
    }

    /** 模拟 token endpoint:返回固定 JSON(notes/185 D2)。 */
    private HttpServer startTokenServer() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/token", exchange -> {
            ObjectNode resp = new ObjectMapper().createObjectNode();
            resp.put("access_token", "trigger-access");
            resp.put("refresh_token", "trigger-refresh");
            resp.put("expires_in", 3600);
            byte[] body = resp.toString().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        return server;
    }

    /**
     * G16 闭环(notes/185 D1~D3):模拟浏览器全链路——
     * 捕获打印的授权 URL → 解析 redirect_uri(含真实端口)→ GET ?code= 回跳 → run() 返回 TokenPair。
     */
    @Test
    void runFullChainWithSimulatedBrowserCallback() throws Exception {
        HttpServer tokenServer = startTokenServer();
        PrintStream originalOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
        try {
            String tokenEndpoint = "http://127.0.0.1:" + tokenServer.getAddress().getPort() + "/token";
            // 异步:等授权 URL 打印并解析后,模拟浏览器回跳(后台线程,不阻塞 run 的 awaitCode)
            Thread browser = new Thread(() -> simulateBrowser(captured));
            browser.setDaemon(true);
            browser.start();

            OAuthFlow.TokenPair pair = OAuthTrigger.run("https://auth.example.com/authorize",
                    tokenEndpoint, "my-client", 10_000L);
            browser.join(2000);

            assertNotNull(pair, "全链路应返回 TokenPair(notes/185 D3)");
            assertEquals("trigger-access", pair.accessToken(), "access_token 应来自 mock token server");
            assertEquals("trigger-refresh", pair.refreshToken(), "refresh_token 应来自 mock token server");
            assertEquals(3600, pair.expiresInSeconds(), "expires_in 应来自 mock token server");
        } finally {
            System.setOut(originalOut);
            tokenServer.stop(0);
        }
    }

    /** 轮询捕获缓冲区,解析授权 URL 里的 redirect_uri,对它 GET ?code=sim-code(notes/185 D1/D4)。 */
    private void simulateBrowser(ByteArrayOutputStream captured) {
        try {
            String authorizeUrl = null;
            for (int i = 0; i < 100 && authorizeUrl == null; i++) {
                Thread.sleep(20);
                String text = captured.toString(StandardCharsets.UTF_8);
                for (String line : text.split("\n")) {
                    if (line.startsWith("https://")) {
                        authorizeUrl = line.trim();
                    }
                }
            }
            if (authorizeUrl == null) {
                return; // 10s 超时路径会走 IOException,由上方断言兜底
            }
            // 从授权 URL 取 redirect_uri(URL 编码)并解码出真实端口回调地址;
            // state 原样带回(notes/347,轮22):回调校验要求授权 URL 的 state 回传
            String redirectUri = null;
            String state = null;
            for (String p : authorizeUrl.split("\\?")[1].split("&")) {
                if (p.startsWith("redirect_uri=")) {
                    redirectUri = URLDecoder.decode(p.substring("redirect_uri=".length()), StandardCharsets.UTF_8);
                } else if (p.startsWith("state=")) {
                    state = URLDecoder.decode(p.substring("state=".length()), StandardCharsets.UTF_8);
                }
            }
            if (redirectUri == null) {
                return;
            }
            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
            String stateQuery = state == null ? "" : "&state=" + state;
            http.send(HttpRequest.newBuilder(URI.create(redirectUri + "?code=sim-code" + stateQuery)).build(),
                    HttpResponse.BodyHandlers.ofString());
        } catch (Exception e) {
            // 模拟浏览器失败 → awaitCode 超时 → 由上方断言兜底
        }
    }
}
