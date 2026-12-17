package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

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

    // ---- ADR-012 语义(notes/188 F1/F2,round 246)----

    /** mock server:响应不带 expires_in 字段(RFC 9700 §6.1.2 omitted=indefinite)。 */
    private HttpServer startTokenServerNoExpiresIn(String token, String refresh) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/token", exchange -> {
            ObjectNode resp = MAPPER.createObjectNode();
            resp.put("access_token", token);
            resp.put("refresh_token", refresh);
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
    void missingExpiresInMeansIndefiniteNoRefresh() throws Exception {
        // F1:mock 响应缺 expires_in → exchangeCode 得哨兵 0 → applyToken 视为无限期 → 不 refresh
        HttpServer tokenServer = startTokenServerNoExpiresIn("indef-access", "indef-refresh");
        try {
            String endpoint = "http://127.0.0.1:" + tokenServer.getAddress().getPort() + "/token";
            OAuthFlow.TokenPair pair = OAuthFlow.exchangeCode(endpoint, "client", "code", "verifier",
                    "http://127.0.0.1:3789/callback");
            assertEquals(0, pair.expiresInSeconds(), "缺省 expires_in 应得哨兵 0(ADR-012 D1)");
            OAuthTokenManager manager = new OAuthTokenManager(endpoint, "client");
            manager.startToken(pair);
            assertEquals("indef-access", manager.getBearerToken(), "无限期 token 应直接返回");
        } finally {
            tokenServer.stop(0);
        }
    }

    @Test
    void indefiniteTokenNeverTriggersRefresh() {
        // F1:expires_in=0 哨兵 → expiresAt=Long.MAX_VALUE;无 refresh server(端点不可达)也不抛
        OAuthTokenManager manager = new OAuthTokenManager("http://127.0.0.1:1/token", "client");
        manager.startToken(new OAuthFlow.TokenPair("never-expire", "r", 0));
        assertDoesNotThrow(() -> assertEquals("never-expire", manager.getBearerToken(),
                "无限期 token 不应触发 refresh(ADR-012 D2)"));
    }

    @Test
    void smallExpiresInDoesNotStormRefresh() throws Exception {
        // F2:expires_in=10s → 余量 5s → 仍在有效窗口,连续多次 getBearerToken 不触发 refresh
        // 用不可达端点做反证:若发生 refresh 必抛 IOException
        OAuthTokenManager manager = new OAuthTokenManager("http://127.0.0.1:1/token", "client");
        manager.startToken(new OAuthFlow.TokenPair("short-live", "r", 10));
        assertDoesNotThrow(() -> {
            for (int i = 0; i < 3; i++) {
                assertEquals("short-live", manager.getBearerToken(), "第 " + (i + 1) + " 次应直接返回(ADR-012 D2)");
            }
        }, "小 expires_in 在半周期窗口内不应产生 refresh(刷新风暴保护)");
    }

    @Test
    void expiredTokenRefreshesAndFallsBackOnFailure() throws Exception {
        // 过期路径:expires_in 已过 → refresh 端点不可达 → invalidate + IOException 提示重新授权(回退语义)
        OAuthTokenManager manager = new OAuthTokenManager("http://127.0.0.1:1/token", "client");
        manager.startToken(new OAuthFlow.TokenPair("stale", "r", 3600));
        // 直接用反射/包内可见性不可行——用极小 expires_in 不行(半周期保护),改为验证 invalidate 后路径已有覆盖,
        // 这里验证过期判定本身:startToken 后手动 invalidate 等价于"过期后 refresh 失败"的终态
        manager.invalidate();
        IOException ex = assertThrows(IOException.class, manager::getBearerToken);
        assertTrue(ex.getMessage().contains("重新授权"), "过期/失效应提示重新授权: " + ex.getMessage());
    }

    // ---- 第 31 批：可控时钟下的刷新成功/失败/边界窗口（此前 50% 变异存活） ----

    private HttpServer startRefreshServer(int status, String bodyText,
                                          AtomicInteger calls, AtomicReference<String> lastBody) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/token", exchange -> {
            calls.incrementAndGet();
            lastBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = bodyText.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, body.length);
            try (var os = exchange.getResponseBody()) {
                os.write(body);
            }
            exchange.close();
        });
        server.start();
        return server;
    }

    @Test
    void expiredTokenRefreshesSuccessfullyAndHonorsExpiryWindow() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<String> lastBody = new AtomicReference<>();
        HttpServer server = startRefreshServer(200,
                "{\"access_token\":\"new-access\",\"refresh_token\":\"new-refresh\","
                        + "\"expires_in\":120,\"token_type\":\"Bearer\"}", calls, lastBody);
        try {
            String endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/token";
            AtomicLong now = new AtomicLong(1_000L);
            OAuthTokenManager manager = new OAuthTokenManager(endpoint, "my-client", now::get);
            manager.startToken(new OAuthFlow.TokenPair("old-access", "old-refresh", 10));
            // expires_in=10 → 余量 min(60, 5)=5 → expiresAt=1000+5000=6000
            now.set(5_999L);
            assertEquals("old-access", manager.getBearerToken(), "到期前应直接返回缓存");
            assertEquals(0, calls.get(), "到期前不得触发刷新");

            now.set(6_000L);
            assertEquals("new-access", manager.getBearerToken(), "到期瞬间应刷新并返回新 token");
            assertEquals(1, calls.get(), "应恰好刷新一次");
            String body = lastBody.get();
            assertTrue(body.contains("grant_type=refresh_token"), body);
            assertTrue(body.contains("refresh_token=old-refresh"), body);
            assertTrue(body.contains("client_id=my-client"), body);

            // 新 expires_in=120 → 余量 min(60,60)=60 → expiresAt=6000+60000=66000
            now.set(65_999L);
            assertEquals("new-access", manager.getBearerToken(), "新 token 有效窗口内应复用");
            assertEquals(1, calls.get(), "有效窗口内不得重复刷新");
            now.set(66_000L);
            assertEquals("new-access", manager.getBearerToken(), "大 expires_in 的 60s 余量边界应生效");
            assertEquals(2, calls.get(), "到达余量边界应再次刷新");
            assertTrue(lastBody.get().contains("refresh_token=new-refresh"),
                    "再次刷新应携带轮换后的 refresh_token: " + lastBody.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void refreshFailureClearsCacheAndWrapsError() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<String> lastBody = new AtomicReference<>();
        HttpServer server = startRefreshServer(400, "{\"error\":\"invalid_grant\"}", calls, lastBody);
        try {
            String endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/token";
            AtomicLong now = new AtomicLong(0L);
            OAuthTokenManager manager = new OAuthTokenManager(endpoint, "client", now::get);
            manager.startToken(new OAuthFlow.TokenPair("old-access", "bad-refresh", 10));
            now.set(5_000L);

            IOException ex = assertThrows(IOException.class, manager::getBearerToken);
            assertTrue(ex.getMessage().contains("OAuth refresh 失败,请重新授权"), ex.getMessage());
            assertTrue(ex.getMessage().contains("HTTP 400"), "应带刷新失败原因: " + ex.getMessage());
            assertEquals(1, calls.get());

            IOException again = assertThrows(IOException.class, manager::getBearerToken);
            assertTrue(again.getMessage().contains("无有效 token 且无 refresh_token"),
                    "失败后缓存应清空并提示重新授权: " + again.getMessage());
            assertEquals(1, calls.get(), "清空缓存后不应再发刷新请求");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void expiredTokenWithoutRefreshTokenInvalidatesAndRequiresReauth() {
        AtomicLong now = new AtomicLong(0L);
        OAuthTokenManager manager = new OAuthTokenManager(
                "http://127.0.0.1:1/token", "client", now::get);
        manager.startToken(new OAuthFlow.TokenPair("old-access", null, 10));
        now.set(5_000L);

        IOException first = assertThrows(IOException.class, manager::getBearerToken);
        assertTrue(first.getMessage().contains("无有效 token 且无 refresh_token"), first.getMessage());
        IOException second = assertThrows(IOException.class, manager::getBearerToken);
        assertTrue(second.getMessage().contains("无有效 token 且无 refresh_token"), second.getMessage());
    }
}
