package dev.jclaudecode.mcp;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.junit.jupiter.api.Assertions.*;

/**
 * OAuthCallbackServer 测试(notes/150,round 190):
 * extractCode 纯函数 + start/awaitCode/close 端到端生命周期。
 */
class OAuthCallbackServerTest {

    @Test
    void extractCodeFirstParam() {
        assertEquals("abc123", OAuthCallbackServer.extractCode("code=abc123&state=xyz"),
                "首个 code 参数应被提取");
    }

    @Test
    void extractCodeAmongOthers() {
        assertEquals("abc123", OAuthCallbackServer.extractCode("state=xyz&code=abc123"),
                "多参数中的 code 应被提取");
    }

    @Test
    void extractCodeMissingReturnsNull() {
        assertNull(OAuthCallbackServer.extractCode(null), "null 查询串应返回 null");
        assertNull(OAuthCallbackServer.extractCode("state=xyz"), "无 code 参数应返回 null");
    }

    @Test
    void startAwaitCodeEndToEnd() throws Exception {
        OAuthCallbackServer callback = new OAuthCallbackServer();
        try {
            String callbackUrl = callback.start();
            assertNotNull(callbackUrl, "start 应返回回调 URL");
            assertTrue(callbackUrl.startsWith("http://127.0.0.1:"), "应绑定 localhost: " + callbackUrl);

            // 模拟授权重定向:GET /callback?code=xyz
            HttpClient client = HttpClient.newHttpClient();
            HttpRequest request = HttpRequest.newBuilder(URI.create(callbackUrl + "?code=xyz-123"))
                    .GET().build();
            HttpResponse<String> resp = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, resp.statusCode(), "回调应返回 200");
            assertTrue(resp.body().contains("授权成功"), "应返回成功页: " + resp.body());

            // awaitCode 应取到 code
            assertEquals("xyz-123", callback.awaitCode(3000), "awaitCode 应取到授权 code");
        } finally {
            callback.close();
        }
    }

    @Test
    void awaitCodeTimesOutWithoutCallback() throws Exception {
        OAuthCallbackServer callback = new OAuthCallbackServer();
        try {
            callback.start();
            assertNull(callback.awaitCode(300), "无回调时应超时返回 null");
        } finally {
            callback.close();
        }
    }
}
