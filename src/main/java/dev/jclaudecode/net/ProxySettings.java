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
 *
 * <p><b>未配置 scheme 的回落(§3.2 决策②,第 19 批)</b>:只要 JCC_ 系/通用变量有任意一个非空,
 * 仍返回自定义 {@link Selector};但某个 scheme 未显式配置代理时,<b>先判回环 / NO_PROXY</b>
 * (命中恒直连,绝不回落到系统代理),未命中则沿用 {@link ProxySelector#getDefault()} 对该 URI
 * 的选择({@code -Dhttps.proxyHost} / {@code java.net.useSystemProxies} 等 JVM 默认继续生效)
 * —— 不再「未配置的 scheme 一律直连」。这样只配了 {@code http_proxy} 时 https 目标、
 * 以及只配了 {@code NO_PROXY} 时未命中白名单的目标,都不会让 JVM 系统属性代理失效。</p>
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
        return new Selector(parse(https, DEFAULT_HTTPS_PORT), parse(http, DEFAULT_HTTP_PORT), noProxy,
                parseUserInfo(https), parseUserInfo(http), ProxySelector.getDefault());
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
        boolean authDetected = parseUserInfo(https) != null || parseUserInfo(http) != null;
        // 展示时对凭据做掩码:只保留 host,不把明文密码带进 /doctor 输出(凭据不落日志)
        return "https=" + (https == null ? "-" : maskUserInfo(https))
                + " http=" + (http == null ? "-" : maskUserInfo(http))
                + " no_proxy=" + (noProxy == null ? "-" : noProxy)
                + (authDetected ? " auth=detected(凭据未透传,请用无认证代理或本地转发)" : "");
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
            // 只取 host 部分建地址;user:pass 凭据由调用方经 parseUserInfo 单独取出存进字段
            // (外部 review P1,见 fromEnvMap/describe —— 不再静默丢弃)
            s = s.substring(at + 1);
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

    /**
     * 从代理取值中提取 {@code scheme://user:pass@host:port} 里的 {@code user:pass}(外部 review P1「代理认证丢弃」)。
     *
     * <p>本仓当前<b>不</b>做代理认证透传:HttpClient 构建点分散在 net/llm/mcp/tool 共 8 处,
     * 集中式接 {@link java.net.Authenticator} 会跨包侵入过多。故这里只把凭据<b>解析进字段</b>,
     * 并在 {@link #describe} 里显式标注,提醒用户改用无认证代理或本地转发。
     * 凭据只存字段用于展示/诊断,绝不落日志、绝不出网。
     *
     * @param raw 原始代理取值(可能含 {@code user:pass@})
     * @return 解码后的 {@code user:pass};无凭据或非 {@code user:pass} 形态返回 null
     */
    static String parseUserInfo(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String s = raw.strip();
        int scheme = s.indexOf("://");
        if (scheme >= 0) {
            s = s.substring(scheme + 3);
        }
        int at = s.indexOf('@');
        if (at <= 0) {
            return null; // 无 '@',或 '@' 前为空 → 无凭据
        }
        String userInfo = s.substring(0, at);
        // 形如 user@host(只有用户名没有 :pass)算不了凭据,不标注
        if (userInfo.indexOf(':') < 0) {
            return null;
        }
        return sourceDecode(userInfo);
    }

    /** 对用户信息做最小 {@code %xx} 百分号解码(代理 URL 里的 user:pass 通常原样,只兜底解码)。 */
    private static String sourceDecode(String value) {
        if (!value.contains("%")) {
            return value;
        }
        try {
            return java.net.URLDecoder.decode(value, java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception e) {
            return value; // 解码失败按原样返回,至少不丢内容
        }
    }

    /**
     * 展示用掩码:把代理 URL 里的 {@code user:pass} 掩成 {@code user:***}(外部 review P1)。
     * /doctor 只保留 host 可判连通性,不把明文密码带进输出;无 {@code @} 或非 user:pass 原样返回。
     */
    static String maskUserInfo(String raw) {
        if (raw == null || !raw.contains("@")) {
            return raw;
        }
        int scheme = raw.indexOf("://");
        String head = "";
        String body = raw;
        if (scheme >= 0) {
            head = raw.substring(0, scheme + 3);
            body = raw.substring(scheme + 3);
        }
        int at = body.indexOf('@');
        if (at <= 0) {
            return raw;
        }
        String userInfo = body.substring(0, at);
        String rest = body.substring(at); // "@host:port..."(含后续,原样保留)
        int colon = userInfo.indexOf(':');
        String user = colon >= 0 ? userInfo.substring(0, colon) : userInfo;
        return head + user + ":***" + rest;
    }

    /**
     * NO_PROXY 命中判定(审查 §8.8 扩展规则形态)。支持:
     * <ul>
     *   <li>{@code *} —— 全部直连;</li>
     *   <li>精确主机名、{@code .后缀}、{@code *.后缀} —— 域名后缀(后两者等价;
     *       {@code *.} 前缀此前被当字面量,整条规则失效);</li>
     *   <li>{@code host:port} —— 带端口规则,由 {@link Selector#select} 传入 URI 端口精确匹配;</li>
     *   <li>{@code a.b.c.d/n} —— IPv4/IPv6 CIDR,只对 IP 字面量主机生效(绝不触发 DNS)。</li>
     * </ul>
     *
     * @param port URI 显式端口;{@code < 0} 表示调用方无端口信息,
     *             此时带端口规则按主机名宽松命中(宁可直连,也不把内网流量送进代理)
     */
    static boolean bypasses(String host, int port, String noProxy) {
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
            if (rule.startsWith("*.")) {
                String base = rule.substring(2);
                if (h.equals(base) || h.endsWith("." + base)) {
                    return true;
                }
                continue;
            }
            int slash = rule.lastIndexOf('/');
            if (slash > 0) {
                if (cidrMatches(h, rule.substring(0, slash), rule.substring(slash + 1))) {
                    return true;
                }
                continue;
            }
            if (rule.startsWith(".")) {
                if (h.endsWith(rule)) {
                    return true;
                }
                continue;
            }
            // host:port —— 只把单个 ':' 当端口分隔符(含多个 ':' 的是 IPv6 字面量,跳过)
            int colon = rule.lastIndexOf(':');
            if (colon > 0 && colon < rule.length() - 1 && rule.indexOf(':') == colon) {
                String ruleHost = rule.substring(0, colon);
                try {
                    int rulePort = Integer.parseInt(rule.substring(colon + 1));
                    if ((h.equals(ruleHost) || h.endsWith("." + ruleHost))
                            && (port < 0 || port == rulePort)) {
                        return true;
                    }
                } catch (NumberFormatException ignored) {
                    // 非纯数字端口:按普通主机名规则继续走下面的精确/后缀判定
                }
                continue;
            }
            if (h.equals(rule) || h.endsWith("." + rule)) {
                return true;
            }
        }
        return false;
    }

    /** 兼容既有两参调用(无端口信息):委托 {@link #bypasses(String, int, String)}。 */
    static boolean bypasses(String host, String noProxy) {
        return bypasses(host, -1, noProxy);
    }

    /**
     * CIDR 匹配:仅当主机与网络地址都是 IP 字面量时才比较,避免为主机名触发 DNS 解析。
     * 按前缀逐字节比较,IPv4(4 字节)与 IPv6(16 字节)共用同一段逻辑。
     */
    private static boolean cidrMatches(String host, String base, String bits) {
        int prefix;
        try {
            prefix = Integer.parseInt(bits);
        } catch (NumberFormatException e) {
            return false;
        }
        if (!isIpLiteral(host) || !isIpLiteral(base)) {
            return false;
        }
        try {
            byte[] addr = java.net.InetAddress.getByName(stripIpv6Brackets(host)).getAddress();
            byte[] net = java.net.InetAddress.getByName(stripIpv6Brackets(base)).getAddress();
            if (addr.length != net.length || prefix < 0 || prefix > addr.length * 8) {
                return false;
            }
            int fullBytes = prefix / 8;
            for (int i = 0; i < fullBytes; i++) {
                if (addr[i] != net[i]) {
                    return false;
                }
            }
            int rem = prefix % 8;
            if (rem > 0) {
                int mask = (0xFF << (8 - rem)) & 0xFF;
                if (((addr[fullBytes] & 0xFF) & mask) != ((net[fullBytes] & 0xFF) & mask)) {
                    return false;
                }
            }
            return true;
        } catch (java.net.UnknownHostException e) {
            return false;
        }
    }

    /** IP 字面量粗判:IPv4 四段 0~255,或含 ':' 的 IPv6;主机名一律返回 false(不解析 DNS)。 */
    private static boolean isIpLiteral(String s) {
        String t = stripIpv6Brackets(s);
        if (t.indexOf(':') >= 0) {
            return true;
        }
        String[] parts = t.split("\\.", -1);
        if (parts.length != 4) {
            return false;
        }
        for (String p : parts) {
            if (p.isEmpty() || p.length() > 3) {
                return false;
            }
            int v = 0;
            for (int i = 0; i < p.length(); i++) {
                char c = p.charAt(i);
                if (c < '0' || c > '9') {
                    return false;
                }
                v = v * 10 + (c - '0');
            }
            if (v > 255) {
                return false;
            }
        }
        return true;
    }

    private static String stripIpv6Brackets(String s) {
        return s.startsWith("[") && s.endsWith("]") ? s.substring(1, s.length() - 1) : s;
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
        /** 代理认证凭据(外部 review P1):https/http 各自 {@code user:pass};无凭据为 null。 */
        private final String httpsProxyUserInfo;
        private final String httpProxyUserInfo;
        /** 未显式配置的 scheme 回落的 JVM 默认选择器(§3.2 决策②;捕获自 fromEnvMap 调用时)。 */
        private final ProxySelector jvmDefault;

        Selector(InetSocketAddress httpsProxy, InetSocketAddress httpProxy, String noProxy,
                String httpsProxyUserInfo, String httpProxyUserInfo, ProxySelector jvmDefault) {
            this.httpsProxy = httpsProxy;
            this.httpProxy = httpProxy;
            this.noProxy = noProxy;
            this.httpsProxyUserInfo = httpsProxyUserInfo;
            this.httpProxyUserInfo = httpProxyUserInfo;
            this.jvmDefault = jvmDefault;
        }

        @Override
        public List<Proxy> select(URI uri) {
            if (uri == null) {
                return List.of(Proxy.NO_PROXY);
            }
            String host = uri.getHost();
            if (isLoopback(host) || bypasses(host, uri.getPort(), noProxy)) {
                return List.of(Proxy.NO_PROXY);
            }
            InetSocketAddress addr = "https".equalsIgnoreCase(uri.getScheme())
                    ? httpsProxy : httpProxy;
            if (addr == null) {
                // §3.2 决策②(第 19 批):该 scheme 未在 JCC_*/通用代理变量里显式配置,
                // 沿用 JVM 默认选择器(-Dhttp(s).proxyHost / java.net.useSystemProxies 等);
                // 此前直接返回 NO_PROXY,导致「只配 http_proxy」时 https 目标、
                // 以及「只配 NO_PROXY」时白名单外目标,系统属性代理全部失效(C3)。
                // 注意:回环 / NO_PROXY 命中已在上面先判,不会回落到系统代理。
                return jvmFallback(uri);
            }
            return List.of(new Proxy(Proxy.Type.HTTP, addr));
        }

        /** 委托 JVM 默认选择器;空/null/异常一律保守回落直连(绝不因系统选择器故障阻断请求)。 */
        private List<Proxy> jvmFallback(URI uri) {
            if (jvmDefault == null || jvmDefault == this) {
                return List.of(Proxy.NO_PROXY);
            }
            try {
                List<Proxy> proxies = jvmDefault.select(uri);
                if (proxies == null || proxies.isEmpty()) {
                    return List.of(Proxy.NO_PROXY);
                }
                return proxies;
            } catch (RuntimeException e) {
                return List.of(Proxy.NO_PROXY);
            }
        }

        @Override
        public void connectFailed(URI uri, SocketAddress sa, java.io.IOException ioe) {
            // 代理连不上时静默直连失败即可,不重试也不打日志(避免把内网拓扑/凭据写进日志)
        }
    }
}
