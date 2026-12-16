package dev.jclaudecode.net;

import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * HTTP(S) 代理(notes/334,学自 soloncode-ref ProxyConfig):解析、协议选择、
 * NO_PROXY 白名单、回环恒直连、未配置回落 JVM 默认选择器。
 */
class ProxySettingsTest {

    private static ProxySelector selector(String https, String http, String noProxy) {
        return ProxySettings.fromEnvMap(Map.of(
                "JCC_HTTPS_PROXY", https == null ? "" : https,
                "JCC_HTTP_PROXY", http == null ? "" : http,
                "JCC_NO_PROXY", noProxy == null ? "" : noProxy));
    }

    private static Proxy first(ProxySelector sel, String uri) {
        List<Proxy> list = sel.select(URI.create(uri));
        assertNotNull(list);
        return list.isEmpty() ? Proxy.NO_PROXY : list.get(0);
    }

    // ---- 解析 ----

    @Test
    void parsesCommonProxyForms() {
        assertEquals(InetSocketAddress.createUnresolved("p.example.com", 8080),
                ProxySettings.parse("p.example.com:8080"));
        assertEquals(InetSocketAddress.createUnresolved("p.example.com", 8080),
                ProxySettings.parse("http://p.example.com:8080"));
        assertEquals(InetSocketAddress.createUnresolved("p.example.com", 8080),
                ProxySettings.parse("http://user:secret@p.example.com:8080"),
                "带凭据的形式要能解析(凭据本身不保留)");
        assertEquals(InetSocketAddress.createUnresolved("p.example.com", 8080),
                ProxySettings.parse("http://p.example.com:8080/path?x=1"));
        assertEquals(InetSocketAddress.createUnresolved("::1", 8080),
                ProxySettings.parse("[::1]:8080"), "IPv6 字面量去方括号");
    }

    @Test
    void proxyWithoutPortUsesSchemeDefault() {
        // §2.19:企业环境 HTTPS_PROXY=https://proxy.corp(不带端口)极常见。
        // 旧实现 port<0 直接返回 null → 所有 https 静默直连,"配了代理却连不上"。
        assertEquals(InetSocketAddress.createUnresolved("proxy.corp", 443),
                ProxySettings.parse("https://proxy.corp"));
        assertEquals(InetSocketAddress.createUnresolved("proxy.corp", 80),
                ProxySettings.parse("http://proxy.corp"));
    }

    @Test
    void httpsProxyVariableDefaultsTo443EvenWithoutScheme() {
        // 没有 scheme 时靠调用方(变量名)给的默认值:fromEnvMap 对 https 变量传 443
        assertEquals(InetSocketAddress.createUnresolved("proxy.corp", 443),
                ProxySettings.parse("proxy.corp", 443));
        assertEquals(InetSocketAddress.createUnresolved("proxy.corp", 80),
                ProxySettings.parse("proxy.corp", 80));
        // 单参版本拿不到"是 http 还是 https",保持旧的保守行为(返回 null 而不是瞎猜)
        assertNull(ProxySettings.parse("proxy.corp"));
    }

    @Test
    void noPortProxyActuallyRoutesThroughProxy() {
        // 端到端:配了无端口代理后,https 目标必须真的走代理(而不是静默直连)
        Proxy first = first(selector("https://proxy.corp", null, null), "https://api.example.com/v1");
        assertEquals(Proxy.Type.HTTP, first.type());
        assertEquals(InetSocketAddress.createUnresolved("proxy.corp", 443), first.address());
    }

    @Test
    void rejectsMalformedProxy() {
        assertNull(ProxySettings.parse(null));
        assertNull(ProxySettings.parse("   "));
        assertNull(ProxySettings.parse("host:notaport"));
        assertNull(ProxySettings.parse("http://user@"), "只有凭据没有主机");
        assertNull(ProxySettings.parse("http://p.example.com:99999"), "端口越界");
    }

    // ---- 选择 ----

    @Test
    void httpsAndHttpTargetsUseRespectiveProxy() {
        ProxySelector sel = selector("https-p:8443", "http-p:8080", null);

        Proxy httpsProxy = first(sel, "https://api.anthropic.com/v1/messages");
        assertEquals(Proxy.Type.HTTP, httpsProxy.type());
        assertEquals(InetSocketAddress.createUnresolved("https-p", 8443), httpsProxy.address());

        Proxy httpProxy = first(sel, "http://example.com/x");
        assertEquals(InetSocketAddress.createUnresolved("http-p", 8080), httpProxy.address());
    }

    @Test
    void unconfiguredSchemeFallsBackToJvmDefault() {
        // §3.2 决策②（第 19 批）：未在 JCC 变量里显式配置的 scheme 不再一律直连，
        // 而是沿用 JVM 默认选择器。这里安装一个"仅 https 返回系统代理"的假默认选择器，
        // 让断言真正验证回落到 JVM 默认（而不是环境本无系统属性代理时的假绿）。
        ProxySelector prev = ProxySelector.getDefault();
        Proxy sysProxy = new Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("sys-p", 3128));
        ProxySelector.setDefault(new ProxySelector() {
            @Override
            public List<Proxy> select(URI uri) {
                return "https".equalsIgnoreCase(uri.getScheme()) ? List.of(sysProxy) : List.of(Proxy.NO_PROXY);
            }

            @Override
            public void connectFailed(URI uri, java.net.SocketAddress sa, java.io.IOException ioe) {
            }
        });
        try {
            ProxySelector sel = selector(null, "http-p:8080", null);
            Proxy httpsTarget = first(sel, "https://api.anthropic.com/v1/messages");
            assertEquals(Proxy.Type.HTTP, httpsTarget.type());
            assertEquals(InetSocketAddress.createUnresolved("sys-p", 3128), httpsTarget.address(),
                    "JCC 未配置 https 代理时应沿用 JVM 默认选择器,不再一律直连");
            assertEquals(InetSocketAddress.createUnresolved("http-p", 8080),
                    first(sel, "http://example.com/x").address(),
                    "显式配置的 scheme 仍优先于 JVM 默认");
        } finally {
            ProxySelector.setDefault(prev);
        }
    }

    @Test
    void noProxyRulesOverrideJvmDefaultAndLoopbackStaysDirect() {
        // §3.2 决策② 叠加顺序硬约束：NO_PROXY 命中仍须直连（不得回落到 JVM 默认代理）；
        // 只配 NO_PROXY 时白名单外目标走 JVM 默认（修复 C3「只配 NO_PROXY 系统属性代理失效」）；
        // 回环恒直连同样优先于 JVM 默认。
        ProxySelector prev = ProxySelector.getDefault();
        Proxy sysProxy = new Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("sys-p", 3128));
        ProxySelector.setDefault(new ProxySelector() {
            @Override
            public List<Proxy> select(URI uri) {
                return List.of(sysProxy);
            }

            @Override
            public void connectFailed(URI uri, java.net.SocketAddress sa, java.io.IOException ioe) {
            }
        });
        try {
            ProxySelector sel = ProxySettings.fromEnvMap(Map.of("JCC_NO_PROXY", "internal.dev"));
            assertEquals(Proxy.NO_PROXY, first(sel, "https://internal.dev/api"),
                    "NO_PROXY 命中必须直连,不得回落到 JVM 默认代理");
            Proxy fallback = first(sel, "https://api.anthropic.com/v1");
            assertEquals(Proxy.Type.HTTP, fallback.type());
            assertEquals(InetSocketAddress.createUnresolved("sys-p", 3128), fallback.address(),
                    "只配 NO_PROXY 时白名单外目标应沿用 JVM 默认代理");
            assertEquals(Proxy.NO_PROXY, first(sel, "http://127.0.0.1:8787/run"),
                    "回环恒直连优先于 JVM 默认");
        } finally {
            ProxySelector.setDefault(prev);
        }
    }

    @Test
    void loopbackAlwaysDirectEvenWithProxy() {
        ProxySelector sel = selector("https-p:8443", "http-p:8080", null);
        assertEquals(Proxy.NO_PROXY, first(sel, "http://127.0.0.1:8787/run"),
                "本机 --serve 不能被代理拦下");
        assertEquals(Proxy.NO_PROXY, first(sel, "http://localhost:8787/run"));
        assertEquals(Proxy.NO_PROXY, first(sel, "http://[::1]:8787/run"));
    }

    @Test
    void noProxyRulesHonored() {
        ProxySelector sel = selector("https-p:8443", "https-p:8443", "internal.dev,.corp,*.cn");

        assertEquals(Proxy.NO_PROXY, first(sel, "https://internal.dev/api"), "精确主机名");
        assertEquals(Proxy.NO_PROXY, first(sel, "https://a.corp/api"), "域后缀");
        assertEquals(Proxy.NO_PROXY, first(sel, "https://x.internal.dev/api"), "子域");
        assertEquals(Proxy.Type.HTTP, first(sel, "https://api.anthropic.com/v1").type(),
                "白名单外仍走代理");
    }

    @Test
    void wildcardNoProxyDisablesEverything() {
        ProxySelector sel = selector("https-p:8443", "https-p:8443", "*");
        assertEquals(Proxy.NO_PROXY, first(sel, "https://api.anthropic.com/v1"));
    }

    @Test
    void unsetEnvFallsBackToJvmDefaultSelector() {
        assertSame(ProxySelector.getDefault(), ProxySettings.fromEnvMap(Map.of()),
                "未配置 ≠ 强制直连:应让 -Dhttp.proxyHost 等 JVM 属性继续生效");
        assertSame(ProxySelector.getDefault(),
                ProxySettings.fromEnvMap(Map.of("JCC_HTTP_PROXY", "  ", "JCC_NO_PROXY", "")));
    }

    @Test
    void jccPrefixWinsOverStandardNames() {
        ProxySelector sel = ProxySettings.fromEnvMap(Map.of(
                "JCC_HTTPS_PROXY", "jcc-p:1", "HTTPS_PROXY", "std-p:2", "https_proxy", "lower-p:3"));
        assertEquals(InetSocketAddress.createUnresolved("jcc-p", 1),
                first(sel, "https://api.anthropic.com/v1").address());
    }


    // ---- 代理认证凭据(外部 review P1「代理认证丢弃」)----

    @Test
    void parseUserInfoExtractsCredentials() {
        assertEquals("user:secret",
                ProxySettings.parseUserInfo("http://user:secret@p.example.com:8080"));
        assertEquals("user:secret",
                ProxySettings.parseUserInfo("https://user:secret@p.com"));
        assertNull(ProxySettings.parseUserInfo("http://p.example.com:8080"), "无凭据 → null");
        assertNull(ProxySettings.parseUserInfo("http://user@host:80"),
                "只有 @ 前用户名没有 :pass → 不算凭据");
        assertNull(ProxySettings.parseUserInfo(null));
        assertNull(ProxySettings.parseUserInfo("   "));
    }

    @Test
    void describeFlagsDetectedAuthCredentials() {
        String desc = ProxySettings.describe(Map.of(
                "JCC_HTTP_PROXY", "http://user:secret@proxy.corp:8080"));
        assertNotNull(desc);
        assertTrue(desc.contains("auth=detected"), desc + " 必须显式标注检测到代理认证");
        // 只标注"检测到",绝不回显明文密码(凭据不出日志、不出网)
        assertFalse(desc.contains("secret"), desc + " 不得泄漏明文密码");
    }

    @Test
    void describeWithoutAuthHasNoFlag() {
        String desc = ProxySettings.describe(Map.of("JCC_HTTP_PROXY", "http://proxy.corp:8080"));
        assertNotNull(desc);
        assertFalse(desc.contains("auth="), "无凭据时不应标注 auth");
    }
}
