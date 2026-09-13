package dev.jclaudecode.net;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * HTTP(S) 代理配置(notes/334,学自 soloncode-ref 的 {@code ProxyConfig} 与
 * {@code GeneralGroupDo.proxy*};零依赖,基于 JDK {@link ProxySelector})。
 *
 * <p><b>为什么需要</b>:企业内网/CI 里出网往往只能走代理,没有代理支持等于工具不可用。
 * 本仓 LLM 与 MCP 两条链路都用 JDK {@code HttpClient},只要统一注入同一个
 * {@link ProxySelector} 即可,无需改任何请求代码。</p>
 *
 * <p><b>环境变量</b>(优先级:JCC_ 前缀 > 通用小写 > 通用大写):
 * <ul>
 *   <li>{@code JCC_HTTPS_PROXY} / {@code https_proxy} / {@code HTTPS_PROXY} —— https 目标走这里</li>
 *   <li>{@code JCC_HTTP_PROXY} / {@code http_proxy} / {@code HTTP_PROXY} —— http 目标走这里</li>
 *   <li>{@code JCC_NO_PROXY} / {@code no_proxy} / {@code NO_PROXY} —— 逗号分隔的直连白名单</li>
 * </ul>
 * 取值形如 {@code http://user:pass@host:port} 或 {@code host:port};缺省端口 http=80、https=443。</p>
 *
 * <p><b>回环一律直连(硬规则)</b>:本机服务({@code --serve} 的 127.0.0.1、MCP OAuth 的
 * localhost 回调)若被代理拦下会直接连不通,故 localhost/127.0.0.1/[::1] 恒不走代理,
 * 不受 NO_PROXY 配置影响。</p>
 *
 * <p><b>未配置时</b>:返回 {@link ProxySelector#getDefault()},让 JVM 自带的
 * {@code -Dhttp.proxyHost} 等系统属性继续生效——不配置 ≠ 强制直连。</p>
 */
public final class ProxySettings {

    private ProxySettings() {
    }

    /** 生产入口:读真实环境变量。 */
    public static ProxySelector fromEnv() {
        return fromEnvMap(System.getenv());
    }

    /** 测试接缝:注入环境变量表(避免依赖真实进程环境)。 */
    static ProxySelector fromEnvMap(Map<String, String> env) {
        String https = firstNonBlank(env, "JCC_HTTPS_PROXY", "https_proxy", "HTTPS_PROXY");
        String http = firstNonBlank(env, "JCC_HTTP_PROXY", "http_proxy", "HTTP_PROXY");
        String noProxy = firstNonBlank(env, "JCC_NO_PROXY", "no_proxy", "NO_PROXY");
        if (https == null && http == null && noProxy == null) {
            return ProxySelector.getDefault();
        }
        return new Selector(parse(https, DEFAULT_HTTPS_PORT), parse(http, DEFAULT_HTTP_PORT), noProxy);
    }

    /**
     * 生效代理的可读摘要(notes/381,供 {@code /doctor}):走与 {@link #fromEnvMap}
     * <b>同一条</b>回退链(JCC_* 优先,兼容通用小写/大写名),只做展示、不改行为——
     * 刻意不在这里重写一遍 firstNonBlank 顺序,避免"诊断说的"与"实际用的"不一致。
     *
     * @param env 环境变量表(生产传 {@code System.getenv()})
     * @return 形如 {@code https=http://p:8080 http=- no_proxy=*.corp};三者都未设置返回 null
     */
    public static String describe(Map<String, String> env) {
        String https = firstNonBlank(env, "JCC_HTTPS_PROXY", "https_proxy", "HTTPS_PROXY");
        String http = firstNonBlank(env, "JCC_HTTP_PROXY", "http_proxy", "HTTP_PROXY");
        String noProxy = firstNonBlank(env, "JCC_NO_PROXY", "no_proxy", "NO_PROXY");
        if (https == null && http == null && noProxy == null) {
            return null;
        }
        return "https=" + (https == null ? "-" : https)
                + " http=" + (http == null ? "-" : http)
                + " no_proxy=" + (noProxy == null ? "-" : noProxy);
    }

    /** 无端口且无 scheme 时按变量名语义推断的默认端口。 */
    private static final int DEFAULT_HTTPS_PORT = 443;
    private static final int DEFAULT_HTTP_PORT = 80;

    /**
     * 解析 {@code host:port} 或 {@code scheme://[user:pass@]host:port};
     * 空/非法返回 null(表示"该协议未配置代理")。
     *
     * <p>无端口时按 scheme 补默认({@code http://} → 80,{@code https://} → 443);
     * 既无端口也无 scheme 时返回 null —— 单参版本拿不到"这个变量是 http 还是 https",
     * 生产走 {@link #parse(String, int)},由调用方给出准确默认值。
     */
    static InetSocketAddress parse(String raw) {
        return parse(raw, -1);
    }

    /**
     * 解析代理地址,无端口时用 {@code defaultPort}。
     *
     * <p><b>为什么要有这个重载</b>(审查 §2.19,round 490):企业环境里
     * {@code HTTPS_PROXY=https://proxy.corp}(不带端口)是极常见的写法,
     * 而旧实现在 {@code port < 0} 时直接返回 null —— 于是所有 https 请求<b>静默直连</b>,
     * 现象是"配了代理却连不上",而类注释明明写着"缺省端口 https=443"。
     *
     * @param raw         原始取值
     * @param defaultPort 无端口时使用的默认值;{@code <= 0} 且无 scheme 可推断时返回 null
     */
    static InetSocketAddress parse(String raw, int defaultPort) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String s = raw.strip();
        String schemeName = "";
        int scheme = s.indexOf("://");
        if (scheme >= 0) {
            schemeName = s.substring(0, scheme).toLowerCase(Locale.ROOT);
            s = s.substring(scheme + 3);
        }
        int at = s.lastIndexOf('@');
        if (at >= 0) {
            s = s.substring(at + 1);   // 丢弃 user:pass(本仓库不支持代理认证,凭据不落日志)
        }
        // 去掉可能的路径/查询(形如 host:port/xxx)
        int slash = s.indexOf('/');
        if (slash >= 0) {
            s = s.substring(0, slash);
        }
        if (s.isBlank()) {
            return null;
        }
        String host = s;
        int port = -1;
        int colon = s.lastIndexOf(':');
        if (colon >= 0 && colon < s.length() - 1) {
            host = s.substring(0, colon);
            try {
                port = Integer.parseInt(s.substring(colon + 1).strip());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        // IPv6 字面量去掉方括号
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        if (port < 0) {
            // 未写端口:先按 scheme 推断,再用调用方给的默认值(由变量名是 http 还是 https 决定)
            if ("https".equals(schemeName)) {
                port = DEFAULT_HTTPS_PORT;
            } else if ("http".equals(schemeName)) {
                port = DEFAULT_HTTP_PORT;
            } else if (defaultPort > 0) {
                port = defaultPort;
            }
        }
        if (host.isBlank() || port < 0 || port > 65535) {
            return null;
        }
        return InetSocketAddress.createUnresolved(host, port);
    }

    /** NO_PROXY 命中判定:精确主机名、{@code .后缀} 域后缀,{@code *} 表示全部直连。 */
    static boolean bypasses(String host, String noProxy) {
        if (noProxy == null || noProxy.isBlank() || host == null || host.isBlank()) {
            return false;
        }
        String h = host.toLowerCase(Locale.ROOT);
        for (String raw : noProxy.split(",")) {
            String rule = raw.strip().toLowerCase(Locale.ROOT);
            if (rule.isEmpty()) {
                continue;
            }
            if (rule.equals("*")) {
                return true;
            }
            if (rule.startsWith(".")) {
                if (h.endsWith(rule)) {
                    return true;
                }
            } else if (h.equals(rule) || h.endsWith("." + rule)) {
                return true;
            }
        }
        return false;
    }

    private static String firstNonBlank(Map<String, String> env, String... keys) {
        for (String k : keys) {
            String v = env.get(k);
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return null;
    }

    /** 回环地址判定(恒直连,见类注释)。 */
    static boolean isLoopback(String host) {
        if (host == null) {
            return false;
        }
        String h = host.toLowerCase(Locale.ROOT);
        return h.equals("localhost") || h.equals("127.0.0.1") || h.equals("::1")
                || h.equals("[::1]") || h.startsWith("127.");
    }

    /** 按协议与 NO_PROXY 决定走代理还是直连的选择器。 */
    static final class Selector extends ProxySelector {

        private final InetSocketAddress httpsProxy;
        private final InetSocketAddress httpProxy;
        private final String noProxy;

        Selector(InetSocketAddress httpsProxy, InetSocketAddress httpProxy, String noProxy) {
            this.httpsProxy = httpsProxy;
            this.httpProxy = httpProxy;
            this.noProxy = noProxy;
        }

        @Override
        public List<Proxy> select(URI uri) {
            if (uri == null) {
                return List.of(Proxy.NO_PROXY);
            }
            String host = uri.getHost();
            if (isLoopback(host) || bypasses(host, noProxy)) {
                return List.of(Proxy.NO_PROXY);
            }
            InetSocketAddress addr = "https".equalsIgnoreCase(uri.getScheme())
                    ? httpsProxy : httpProxy;
            if (addr == null) {
                return List.of(Proxy.NO_PROXY);
            }
            return List.of(new Proxy(Proxy.Type.HTTP, addr));
        }

        @Override
        public void connectFailed(URI uri, SocketAddress sa, java.io.IOException ioe) {
            // 代理连不上时静默直连失败即可,不重试也不打日志(避免把内网拓扑/凭据写进日志)
        }
    }
}
