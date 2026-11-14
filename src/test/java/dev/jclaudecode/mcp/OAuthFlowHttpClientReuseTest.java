package dev.jclaudecode.mcp;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * C2 纪律测试(第 3 批 C 路):OAuthFlow 必须复用<b>一个</b>共享 {@link HttpClient}。
 *
 * <p>修复前 {@code exchangeCode} / {@code refreshToken} 各自在方法内 new 一个 HttpClient 且从不
 * close,JDK 每实例一个 selector 线程 + 连接池,小 {@code expires_in} 时按刷新次数无界累积。
 * 修复前 OAuthFlow(含嵌套类)里没有任何 {@code static HttpClient} 字段 —— 本用例的
 * "找到共享实例"断言<b>精确变红</b>。
 *
 * <p>与 HttpTransport 的已知取舍区分:后者实例数受 MCP 配置条目数限制(有界),OAuthFlow 是
 * 按刷新次数无界,故不能沿用"不 close"的取舍,必须共享。
 */
class OAuthFlowHttpClientReuseTest {

    /** 扫描 OAuthFlow 及其嵌套类里的 static HttpClient 字段(兼容 lazy Holder 形态)。 */
    private static Field sharedClientField() {
        List<Class<?>> targets = new ArrayList<>();
        targets.add(OAuthFlow.class);
        Collections.addAll(targets, OAuthFlow.class.getDeclaredClasses());
        for (Class<?> c : targets) {
            for (Field f : c.getDeclaredFields()) {
                if (HttpClient.class.isAssignableFrom(f.getType())
                        && Modifier.isStatic(f.getModifiers())) {
                    return f;
                }
            }
        }
        return null;
    }

    @Test
    void oauthFlowSharesOneHttpClientAcrossExchangeAndRefresh() throws Exception {
        Field shared = sharedClientField();
        // 修复前:HttpClient 只是两个方法里的局部变量,没有共享字段 → 精确变红
        assertNotNull(shared,
                "OAuthFlow 必须持有静态共享 HttpClient,不能每次 exchangeCode/refreshToken 新建"
                        + "(JDK 每实例一个 selector 线程+连接池,按刷新次数无界累积)");
        shared.setAccessible(true);
        HttpClient client = (HttpClient) shared.get(null);
        assertNotNull(client, "共享 HttpClient 必须已初始化且非 null");
        assertTrue(shared.getDeclaringClass().getName().startsWith("dev.jclaudecode.mcp.OAuthFlow"),
                "共享字段应声明在 OAuthFlow 内,而非 JDK 内部类: " + shared);

        // 真实 token 往返:确认复用共享 client 后公开 API 与现有测试语义不变
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/token", ex -> {
            byte[] body = "{\"access_token\":\"a\",\"refresh_token\":\"r\",\"expires_in\":3600}"
                    .getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/token";
            assertEquals("a", OAuthFlow.exchangeCode(url, "cid", "code", "verifier",
                    "http://127.0.0.1/callback").accessToken(), "exchangeCode 仍须正常换 token");
            assertEquals("a", OAuthFlow.refreshToken(url, "cid", "r").accessToken(),
                    "refreshToken 仍须正常刷新");
            // 多次往返后共享实例不得被替换(防止"每次调用重新赋值静态字段"的伪共享)
            assertSame(client, shared.get(null), "多次 token 往返后共享实例不得被替换");
        } finally {
            server.stop(0);
        }
    }
}
