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
 * OAuthTokenManager 边界测试(notes/166):无 token/invalidate 后路径覆盖。
 */
class OAuthTokenManagerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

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
            try (var os = exchange.getResponseBody()) { os.write(body); }
            exchange.close();
        });
        server.start();
        return server;
    }

    @Test
    void getBearerTokenWithNoTokenThrows() {
        OAuthTokenManager manager = new OAuthTokenManager("http://localhost/token", "client");
        IOException ex = assertThrows(IOException.class, manager::getBearerToken,
                "无 token 时应抛 IOException");
        assertTrue(ex.getMessage().contains("重新授权"), "错误消息应提示重新授权: " + ex.getMessage());
    }

    @Test
    void invalidateThenGetThrows() throws Exception {
        HttpServer tokenServer = startTokenServer("t1", "r1", 3600);
        try {
            String endpoint = "http://127.0.0.1:" + tokenServer.getAddress().getPort() + "/token";
            OAuthTokenManager manager = new OAuthTokenManager(endpoint, "client");
            manager.startToken(new OAuthFlow.TokenPair("valid", "refresh-ok", 3600));
            assertEquals("valid", manager.getBearerToken(), "初始 token 应有效");
            manager.invalidate();
            IOException ex = assertThrows(IOException.class, manager::getBearerToken,
                    "invalidate 后应抛 IOException");
            assertTrue(ex.getMessage().contains("重新授权"), "invalidate 后应提示重新授权: " + ex.getMessage());
        } finally {
            tokenServer.stop(0);
        }
    }
}
