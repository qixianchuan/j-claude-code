package dev.jclaudecode.net;

import org.junit.jupiter.api.Test;

import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 批次 1 A 路:审查报告 §8.8 —— NO_PROXY 只认精确名 / {@code .后缀} / {@code *},
 * 导致 {@code *.corp.example.com}、{@code 10.0.0.0/8}、{@code intranet:8080} 全部失效。
 */
class ProxySettingsAuditTest {

    private static Proxy first(ProxySelector sel, String uri) {
        List<Proxy> list = sel.select(URI.create(uri));
        return list.isEmpty() ? Proxy.NO_PROXY : list.get(0);
    }

    private static ProxySelector selector(String noProxy) {
        return ProxySettings.fromEnvMap(Map.of(
                "JCC_HTTPS_PROXY", "proxy.corp:8443",
                "JCC_HTTP_PROXY", "proxy.corp:8080",
                "JCC_NO_PROXY", noProxy));
    }

    /** 缺陷态:带 {@code *.} 前缀的规则被当成字面量,任何主机都不命中 → 红。 */
    @Test
    void wildcardPrefixRuleMatchesDomainAndSubdomains() {
        assertTrue(ProxySettings.bypasses("a.corp.example.com", "*.corp.example.com"));
        assertTrue(ProxySettings.bypasses("corp.example.com", "*.corp.example.com"),
                "通配基域本身也应直连(与 curl 的 *.domain 口径一致)");
        assertFalse(ProxySettings.bypasses("evilcorp.example.com", "*.corp.example.com"),
                "不能被看似相近的域名骗过");
    }

    /** 缺陷态:CIDR 规则完全没被解析 → 红。 */
    @Test
    void cidrRuleMatchesIpLiteralsOnly() {
        assertTrue(ProxySettings.bypasses("10.1.2.3", "10.0.0.0/8"));
        assertTrue(ProxySettings.bypasses("192.168.1.10", "192.168.1.0/24"));
        assertFalse(ProxySettings.bypasses("11.1.2.3", "10.0.0.0/8"));
        assertFalse(ProxySettings.bypasses("not-an-ip.example.com", "10.0.0.0/8"),
                "域名不得为匹配 CIDR 而触发 DNS 解析");
    }

    /** 缺陷态:带端口的规则整条被当主机名,端口永远不匹配 → 红。 */
    @Test
    void hostPortRuleIsHonoredBySelector() {
        assertEquals(Proxy.NO_PROXY, first(selector("intranet:8080"), "http://intranet:8080/api"));
        assertEquals(Proxy.Type.HTTP,
                first(selector("intranet:8080"), "http://intranet:9090/api").type(),
                "端口不匹配仍应走代理(精确匹配,不是按主机名一刀切)");
    }

    /** 扩展不得破坏既有的精确名 / {@code .后缀} / {@code *} 语义。 */
    @Test
    void existingRuleFormsStillWorkAlongsideNewOnes() {
        ProxySelector sel = selector("internal.dev,.corp,10.0.0.0/8,*.cn,intranet:8080");
        assertEquals(Proxy.NO_PROXY, first(sel, "https://internal.dev/api"), "精确主机名");
        assertEquals(Proxy.NO_PROXY, first(sel, "https://a.corp/api"), "域后缀");
        assertEquals(Proxy.NO_PROXY, first(sel, "https://x.internal.dev/api"), "子域");
        assertEquals(Proxy.NO_PROXY, first(sel, "https://foo.cn/api"), "*. 前缀规则");
        assertEquals(Proxy.NO_PROXY, first(sel, "https://10.9.9.9/api"), "CIDR 规则");
        assertEquals(Proxy.Type.HTTP, first(sel, "https://api.anthropic.com/v1").type(),
                "白名单外仍走代理");
    }
}
