package dev.jclaudecode.mcp;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 审查 §2.3(round 507):旧协议 server 在 SSE 流里给出的 {@code endpoint} 必须与
 * {@code startUrl} 同源,否则后续 JSON-RPC(连同 Authorization/OAuth Bearer)会被发往
 * 任意主机 —— 凭据外发。
 *
 * <p><b>要守的能力</b>:旧协议允许 server 指定 POST 地址,规范并未要求同源;客户端必须
 * 自己把住这道门。相对路径(如 {@code /messages})解析后天然同源,绝对 URL 必须逐项核对。
 */
class LegacyEndpointOriginTest {

    private static final URI START = URI.create("https://mcp.example.com/sse");

    @Test
    void relativeEndpointResolvesSameOrigin() throws Exception {
        assertEquals("https://mcp.example.com/messages",
                HttpTransport.sameOriginEndpoint(START, "/messages").toString());
    }

    @Test
    void absoluteEndpointSameOriginIsAccepted() throws Exception {
        assertEquals("https://mcp.example.com/messages",
                HttpTransport.sameOriginEndpoint(START, "https://mcp.example.com/messages").toString());
        // 端口显式写全也算同源
        assertEquals("https://mcp.example.com:443/messages",
                HttpTransport.sameOriginEndpoint(START, "https://mcp.example.com:443/messages").toString());
    }

    @Test
    void crossOriginEndpointIsRejected() {
        assertThrows(IOException.class,
                () -> HttpTransport.sameOriginEndpoint(START, "http://attacker.tld/collect"),
                "绝对 URL 指向异源主机时必须拒绝(否则凭据外发)");
        assertThrows(IOException.class,
                () -> HttpTransport.sameOriginEndpoint(START, "https://evil.example.com/collect"));
    }

    @Test
    void schemeDowngradeIsRejected() {
        assertThrows(IOException.class,
                () -> HttpTransport.sameOriginEndpoint(START, "http://mcp.example.com/messages"),
                "https→http 降级必须拒绝");
    }

    @Test
    void differentPortIsRejected() {
        assertThrows(IOException.class,
                () -> HttpTransport.sameOriginEndpoint(START, "https://mcp.example.com:8443/messages"),
                "异端口不算同源");
    }

    @Test
    void nonHttpSchemeIsRejected() {
        assertThrows(IOException.class,
                () -> HttpTransport.sameOriginEndpoint(START, "file:///etc/passwd"),
                "非 http/https 协议必须拒绝");
    }

    /**
     * 批次 9（2026-12-16）回归锚点：OPEN-ITEMS §2.20「同源比较前两侧都必须有有效主机名」。
     *
     * <p>旧口径直接写 {@code eqIgnoreCase(a.getHost(), b.getHost())}，
     * {@code null == null} 为真 —— 两侧都是无主机名的层级 URI（如 {@code https:///sse}）
     * 时会被判成"同源"，把加固前的那条判据当场暴露。修复后必须抛 {@code IOException}。
     */
    @Test
    void missingHostnameOnBothSidesIsRejected() {
        URI hostlessStart = URI.create("https:///sse"); // 合法层级 URI，但 getHost() == null
        assertThrows(IOException.class,
                () -> HttpTransport.sameOriginEndpoint(hostlessStart, "https:///messages"),
                "两侧都没有有效主机名时不得因『null 等于 null』判同源");
    }
}
