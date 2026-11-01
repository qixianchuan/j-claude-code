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

    @Test
    void stateMismatchIsRejected() throws Exception {
        // notes/347(轮22):登记期望 state 后,回调带回错误 state 应 400 且不完成 codeFuture(CSRF 防护)
        OAuthCallbackServer callback = new OAuthCallbackServer();
        try {
            String callbackUrl = callback.start("expected-state");
            HttpClient client = HttpClient.newHttpClient();
            HttpRequest request = HttpRequest.newBuilder(URI.create(callbackUrl + "?code=xyz-123&state=evil"))
                    .GET().build();
            HttpResponse<String> resp = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(400, resp.statusCode(), "state 不符应返回 400");
            assertNull(callback.awaitCode(300), "state 校验失败不得交付 code");
        } finally {
            callback.close();
        }
    }

    @Test
    void stateMatchDeliversCode() throws Exception {
        // notes/347(轮22):state 原样带回时应正常交付 code
        OAuthCallbackServer callback = new OAuthCallbackServer();
        try {
            String callbackUrl = callback.start("expected-state");
            HttpClient client = HttpClient.newHttpClient();
            HttpRequest request = HttpRequest.newBuilder(URI.create(callbackUrl + "?code=xyz-123&state=expected-state"))
                    .GET().build();
            HttpResponse<String> resp = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, resp.statusCode(), "state 一致应返回 200");
            assertEquals("xyz-123", callback.awaitCode(3000), "state 校验通过应交付 code");
        } finally {
            callback.close();
        }
    }

    @Test
    void percentEncodedParamIsDecodedOnceNotTwice() {
        // R543(P2-4)：取的是 rawQuery 却不解码，而 OAuthFlow 发往 token 端点时又 urlEncode 一次 ——
        // code 里真实存在的 + / =（Microsoft/Google/企业 IdP 常见）被二次编码（abc%2Bdef → abc%252Bdef），
        // 服务端解出的是错 code → 永远 invalid_grant，表现为"授权页成功、CLI 一直失败"。
        assertEquals("abc+def", OAuthCallbackServer.extractState("code=x&state=abc%2Bdef"),
                "rawQuery 必须按百分号解码一次");
        assertEquals("a b", OAuthCallbackServer.extractState("state=a+b"),
                "form 语义下 '+' 是空格（RFC 6749 回调按 x-www-form-urlencoded 解析）");
        assertEquals("%zz", OAuthCallbackServer.extractState("state=%zz"),
                "畸形百分号序列退回原串，不抛");
    }
}
