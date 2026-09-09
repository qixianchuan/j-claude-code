package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/**
 * MCP OAuth 端到端集成测试(notes/159):
 * 模拟 token endpoint,验证 exchangeCode→OAuthTokenManager→Bearer 附加完整链路。
 */
class OAuthIntegrationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 模拟 token endpoint: 返回 access_token + refresh_token + expires_in。 */
    private HttpServer startTokenServer(String token, String refresh, int expiresIn) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/token", exchange -> {
            ObjectNode resp = MAPPER.createObjectNode();
            resp.put("access_token", token);
            resp.put("refresh_token", refresh);
            resp.put("expires_in", expiresIn);
            resp.put("token_type", "Bearer");
            byte[] body = resp.toString().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (var os = exchange.getResponseBody()) {
                os.write(body);
            }
            exchange.close();
        });
        server.start();
        return server;
    }

    @Test
    void exchangeCodeReturnsTokenPair() throws Exception {
        HttpServer tokenServer = startTokenServer("test-access-123", "test-refresh-456", 3600);
        try {
            String endpoint = "http://127.0.0.1:" + tokenServer.getAddress().getPort() + "/token";
            OAuthFlow.TokenPair pair = OAuthFlow.exchangeCode(endpoint, "my-client", "auth-code",
                    "verifier-abc", "http://127.0.0.1:3789/callback");
            assertEquals("test-access-123", pair.accessToken(), "access_token 应匹配");
            assertEquals("test-refresh-456", pair.refreshToken(), "refresh_token 应匹配");
            assertEquals(3600, pair.expiresInSeconds(), "expires_in 应匹配");
        } finally {
            tokenServer.stop(0);
        }
    }

    @Test
    void exchangeCodeForwardsRedirectUri() throws Exception {
        // R234(notes/184 D3):钉住 redirect_uri 透传语义——form 里的 redirect_uri 必须等于传入值
        String[] seenBody = {null};
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/token", exchange -> {
            seenBody[0] = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            ObjectNode resp = MAPPER.createObjectNode();
            resp.put("access_token", "a");
            byte[] body = resp.toString().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            String endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/token";
            OAuthFlow.exchangeCode(endpoint, "my-client", "code", "verifier", "http://127.0.0.1:3789/callback");
        } finally {
            server.stop(0);
        }
        assertNotNull(seenBody[0], "应收到 token 请求体");
        assertTrue(seenBody[0].contains("redirect_uri=http%3A%2F%2F127.0.0.1%3A3789%2Fcallback"),
                "redirect_uri 应逐字节透传(RFC 6749 §3.1.2.2): " + seenBody[0]);
    }

    @Test
    void refreshTokenReturnsNewToken() throws Exception {
        HttpServer tokenServer = startTokenServer("new-access-789", "new-refresh-012", 7200);
        try {
            String endpoint = "http://127.0.0.1:" + tokenServer.getAddress().getPort() + "/token";
            OAuthFlow.TokenPair pair = OAuthFlow.refreshToken(endpoint, "my-client", "old-refresh");
            assertEquals("new-access-789", pair.accessToken(), "新 access_token 应匹配");
            assertEquals("new-refresh-012", pair.refreshToken(), "新 refresh_token 应匹配");
        } finally {
            tokenServer.stop(0);
        }
    }

    @Test
    void refreshTokenHttpErrorReturnsIOException() throws Exception {
        // G12 闭环(notes/172 D1):token server 返回 500 → IOException 含状态码
        HttpServer errorServer = startTokenErrorServer(500);
        try {
            String endpoint = "http://127.0.0.1:" + errorServer.getAddress().getPort() + "/token";
            IOException ex = assertThrows(IOException.class,
                    () -> OAuthFlow.refreshToken(endpoint, "my-client", "old-refresh"),
                    "HTTP 500 应抛 IOException");
            assertTrue(ex.getMessage().contains("500"),
                    "IOException 应含 HTTP 状态码 500: " + ex.getMessage());
        } finally {
            errorServer.stop(0);
        }
    }

    /** 模拟 token endpoint:返回错误码。 */
    private HttpServer startTokenErrorServer(int statusCode) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/token", exchange -> {
            String error = "{\"error\":\"invalid_grant\"}";
            byte[] body = error.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(statusCode, body.length);
            try (var os = exchange.getResponseBody()) { os.write(body); }
            exchange.close();
        });
        server.start();
        return server;
    }

    @Test
    void exchangeCodeHttpErrorReturnsIOException() throws Exception {
        // G11 闭环(notes/171 D1):token server 返回 400 → IOException 含状态码
        HttpServer errorServer = startTokenErrorServer(400);
        try {
            String endpoint = "http://127.0.0.1:" + errorServer.getAddress().getPort() + "/token";
            IOException ex = assertThrows(IOException.class,
                    () -> OAuthFlow.exchangeCode(endpoint, "my-client", "bad-code", "verifier"),
                    "HTTP 400 应抛 IOException");
            assertTrue(ex.getMessage().contains("400"),
                    "IOException 应含 HTTP 状态码 400: " + ex.getMessage());
        } finally {
            errorServer.stop(0);
        }
    }

    @Test
    void tokenManagerReturnsBearer() throws Exception {
        HttpServer tokenServer = startTokenServer("mgr-access-xyz", "mgr-refresh-uvw", 3600);
        try {
            String endpoint = "http://127.0.0.1:" + tokenServer.getAddress().getPort() + "/token";
            OAuthTokenManager manager = new OAuthTokenManager(endpoint, "my-client");
            OAuthFlow.TokenPair initial = OAuthFlow.exchangeCode(endpoint, "my-client", "code", "verifier");
            manager.startToken(initial);
            String bearer = manager.getBearerToken();
            assertEquals("mgr-access-xyz", bearer, "getBearerToken 应返回 access_token");
        } finally {
            tokenServer.stop(0);
        }
    }
}
