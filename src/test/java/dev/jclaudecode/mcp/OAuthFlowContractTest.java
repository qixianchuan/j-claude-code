package dev.jclaudecode.mcp;

import dev.jclaudecode.testing.TestHttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 40 批：OAuthFlow 契约与边界补测。
 *
 * <p>此前定向 PIT 57 变异 36 killed（63%）、无覆盖 3：parseChallenge 边界、authorizeUrl 已带 query、
 * urlEncode 全字符族边界、废弃 4 参 exchangeCode、缺/空白 access_token、refresh 缺省字段与
 * 中断标志恢复均缺判别断言。
 */
class OAuthFlowContractTest {

    private static final OAuthFlow.PkcePair PKCE = new OAuthFlow.PkcePair(
            "verifier0123456789012345678901234567890123456789", "challenge-value");

    @Test
    void parseChallengeBoundaries() {
        assertEquals("https://a.example/auth",
                OAuthFlow.parseChallenge("authorization_endpoint=https://a.example/auth"),
                "marker 位于下标 0 也应解析（idx<0 边界）");
        assertEquals("https://a.example/auth",
                OAuthFlow.parseChallenge("Bearer authorization_endpoint=https://a.example/auth realm=\"x\""),
                "无引号值按空格截断");
        assertEquals("https://a.example/auth",
                OAuthFlow.parseChallenge("Bearer authorization_endpoint=https://a.example/auth,"),
                "尾部单个逗号应去掉");
        assertEquals("https://a.example/auth",
                OAuthFlow.parseChallenge("Bearer authorization_endpoint=\"https://a.example/auth\", realm=\"x\""),
                "带引号值到下一个引号为止");
        assertNull(OAuthFlow.parseChallenge("Bearer authorization_endpoint=\"   \""),
                "空白带引号值视为缺失");
        assertNull(OAuthFlow.parseChallenge("Bearer authorization_endpoint=,"),
                "仅逗号去尾后视为缺失");
        assertNull(OAuthFlow.parseChallenge(""),
                "空串返回 null");
    }

    @Test
    void authorizeUrlUsesAmpersandWhenEndpointHasQueryAndEncodesBoundaries() {
        String endpoint = "https://a.example/auth?tenant=1";
        String clientId = "azAZ09-_.~@[/`{:" + " ";
        String state = "a b&c=d中";
        String redirect = "http://127.0.0.1:9/cb?x=1&y=2";
        String url = OAuthFlow.authorizeUrl(endpoint, clientId, PKCE, redirect, state);

        assertTrue(url.startsWith(endpoint + "&response_type=code"), url);
        assertFalse(url.contains("?response_type=code"), "已有 query 时不得再拼接 ?: " + url);
        assertTrue(url.contains("client_id=azAZ09-_.~%40%5B%2F%60%7B%3A%20"), url);
        assertTrue(url.contains("redirect_uri=http%3A%2F%2F127.0.0.1%3A9%2Fcb%3Fx%3D1%26y%3D2"), url);
        assertTrue(url.contains("state=a%20b%26c%3Dd%E4%B8%AD"), "UTF-8 多字节应按字节百分号编码: " + url);
        assertTrue(url.contains("code_challenge=challenge-value&code_challenge_method=S256"), url);
    }

    @Test
    void deprecatedExchangeCodeUsesFixedCallbackAndReturnsToken() throws Exception {
        AtomicReference<String> captured = new AtomicReference<>("");
        try (TestHttpServer server = TestHttpServer.start()) {
            server.context("/token", ex -> {
                captured.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                byte[] body = ("{\"access_token\":\"tok-1\",\"refresh_token\":\"ref-1\",\"expires_in\":3600}")
                        .getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "application/json");
                ex.sendResponseHeaders(200, body.length);
                try (var os = ex.getResponseBody()) {
                    os.write(body);
                }
            });
            @SuppressWarnings("deprecation")
            OAuthFlow.TokenPair token = OAuthFlow.exchangeCode(server.url("/token"), "cli",
                    "code x", "ver y");
            assertEquals("tok-1", token.accessToken());
            assertEquals("ref-1", token.refreshToken());
            assertEquals(3600, token.expiresInSeconds());
        }
        String body = captured.get();
        assertTrue(body.contains("grant_type=authorization_code"), body);
        assertTrue(body.contains("redirect_uri=http%3A%2F%2F127.0.0.1%2Fcallback"), body);
        assertTrue(body.contains("code=code%20x"), body);
        assertTrue(body.contains("code_verifier=ver%20y"), body);
    }

    @Test
    void exchangeCodeRejectsMissingOrBlankAccessTokenAndNon200() throws Exception {
        try (TestHttpServer server = TestHttpServer.start()) {
            server.json("/blank", 200, "{\"access_token\":\"   \"}");
            server.json("/none", 200, "{\"refresh_token\":\"r\"}");
            server.text("/err", 500, "boom");
            server.json("/ok", 200, "{\"access_token\":\"tok\"}");

            IOException blank = assertThrows(IOException.class, () -> OAuthFlow.exchangeCode(
                    server.url("/blank"), "c", "code", "v", "http://127.0.0.1/cb"));
            assertTrue(blank.getMessage().contains("OAuth token response missing access_token"),
                    blank.getMessage());

            IOException none = assertThrows(IOException.class, () -> OAuthFlow.exchangeCode(
                    server.url("/none"), "c", "code", "v", "http://127.0.0.1/cb"));
            assertTrue(none.getMessage().contains("missing access_token"), none.getMessage());

            IOException err = assertThrows(IOException.class, () -> OAuthFlow.exchangeCode(
                    server.url("/err"), "c", "code", "v", "http://127.0.0.1/cb"));
            assertTrue(err.getMessage().contains("OAuth token exchange HTTP 500"), err.getMessage());
            assertTrue(err.getMessage().contains("boom"), err.getMessage());

            OAuthFlow.TokenPair ok = OAuthFlow.exchangeCode(server.url("/ok"), "c", "code", "v",
                    "http://127.0.0.1/cb");
            assertEquals("tok", ok.accessToken());
            assertNull(ok.refreshToken(), "缺 refresh_token 时为 null");
            assertEquals(0, ok.expiresInSeconds(), "缺 expires_in 默认哨兵 0");
        }
    }

    @Test
    void refreshTokenHandlesBlankMissingNewRefreshAndNon200() throws Exception {
        try (TestHttpServer server = TestHttpServer.start()) {
            server.json("/blank", 200, "{\"access_token\":\" \"}");
            server.json("/ok", 200, "{\"access_token\":\"new-tok\"}");
            server.json("/rotated", 200,
                    "{\"access_token\":\"new-tok\",\"refresh_token\":\"rotated-ref\",\"expires_in\":120}");
            server.text("/err", 503, "down");

            IOException blank = assertThrows(IOException.class,
                    () -> OAuthFlow.refreshToken(server.url("/blank"), "c", "old-ref"));
            assertTrue(blank.getMessage().contains("OAuth refresh response missing access_token"),
                    blank.getMessage());

            OAuthFlow.TokenPair kept = OAuthFlow.refreshToken(server.url("/ok"), "c", "old-ref");
            assertEquals("new-tok", kept.accessToken());
            assertEquals("old-ref", kept.refreshToken(), "响应未给新 refresh_token 时保留旧值");
            assertEquals(0, kept.expiresInSeconds());

            OAuthFlow.TokenPair rotated = OAuthFlow.refreshToken(server.url("/rotated"), "c", "old-ref");
            assertEquals("rotated-ref", rotated.refreshToken());
            assertEquals(120, rotated.expiresInSeconds());

            IOException err = assertThrows(IOException.class,
                    () -> OAuthFlow.refreshToken(server.url("/err"), "c", "old-ref"));
            assertTrue(err.getMessage().contains("OAuth refresh HTTP 503"), err.getMessage());
        }
    }

    @Test
    void interruptedExchangeAndRefreshRestoreFlagAndWrap() {
        Thread.currentThread().interrupt();
        try {
            IOException ex = assertThrows(IOException.class, () -> OAuthFlow.exchangeCode(
                    "http://127.0.0.1:1/token", "c", "code", "v", "http://127.0.0.1/cb"));
            assertTrue(ex.getMessage().contains("OAuth token exchange interrupted"), ex.getMessage());
            assertTrue(Thread.currentThread().isInterrupted(), "exchange 应恢复中断标记");

            IOException ex2 = assertThrows(IOException.class, () -> OAuthFlow.refreshToken(
                    "http://127.0.0.1:1/token", "c", "old-ref"));
            assertTrue(ex2.getMessage().contains("OAuth refresh interrupted"), ex2.getMessage());
            assertTrue(Thread.currentThread().isInterrupted(), "refresh 应恢复中断标记");
        } finally {
            Thread.interrupted();
        }
    }
}