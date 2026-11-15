package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * WebFetch 工具(notes/375,阶段十 G57;学自 Claude Code WebFetch 与 Gemini CLI Web Fetch):
 * 拉取网页并做**粗提取**转文本——模型能自己查文档/issue,不再依赖用户贴内容。
 *
 * <p><b>零依赖的粗提取</b>:正则剥 {@code script/style}、剥标签、解码常用实体、
 * 折叠空行。这不是 HTML 解析器,祭出"粗提取"三个字就是不承诺保真;
 * 复杂页面提取质量有限,但文档/博客/issue 这类正文为主的页面够用。
 *
 * <p><b>权限定位</b>:readOnly=false——出网是敏感边界,默认走权限询问,
 * 允许规则可放行常用域;代理/超时复用既有基建(notes/334/335)。
 *
 * <p><b>体积防线</b>:响应体最多读 {@link #MAX_BODY_BYTES},正文输出上限
 * {@link #DEFAULT_MAX_CHARS}(可传 maxChars 调,上限 {@link #MAX_CHARS_LIMIT})。
 */
public final class WebFetchTool implements Tool {

    public static final String NAME = "WebFetch";
    /** 响应体最多读 2MB:防一个巨型页面撑爆内存。 */
    static final long MAX_BODY_BYTES = 2L * 1024 * 1024;
    /** 默认输出字符上限(对齐 TruncateService 的量级)。 */
    public static final int DEFAULT_MAX_CHARS = 20_000;
    /** maxChars 可调的上限。 */
    public static final int MAX_CHARS_LIMIT = 100_000;

    private static final Pattern SCRIPT = Pattern.compile("(?is)<script\\b.*?</script>");
    private static final Pattern STYLE = Pattern.compile("(?is)<style\\b.*?</style>");
    private static final Pattern TAGS = Pattern.compile("<[^>]*>");
    private static final Pattern BLOCK_END = Pattern.compile(
            "(?i)</(p|div|li|tr|h[1-6]|section|article)(\\s[^>]*)?>|<br\\s*/?>");
    private static final Pattern MULTIPLE_BLANKS = Pattern.compile("\n{3,}");

    private final HttpClient http;

    /** 生产:代理/超时复用既有基建(notes/334/335)。 */
    public WebFetchTool() {
        this(HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(dev.jclaudecode.net.Timeouts.connectMillis()))
                // R502:重定向改为逐跳手动跟随(NEVER + 手动循环),每一跳都重新过
                // SSRF 校验 —— 否则公网 30x 跳内网会绕过发送前的地址检查
                .followRedirects(HttpClient.Redirect.NEVER)
                .proxy(dev.jclaudecode.net.ProxySettings.fromEnv())
                .build());
    }

    /** 测试接缝:注入 HttpClient(指向本地 HttpServer)。 */
    WebFetchTool(HttpClient http) {
        this.http = http;
    }

    @Override
    public ToolSpec spec() {
        ObjectNode properties = JsonNodeFactory.instance.objectNode();
        ObjectNode url = properties.putObject("url");
        url.put("type", "string");
        url.put("description", "要拉取的 http/https 地址");
        ObjectNode maxChars = properties.putObject("maxChars");
        maxChars.put("type", "integer");
        maxChars.put("description", "返回正文的字符上限(默认 " + DEFAULT_MAX_CHARS
                + ",上限 " + MAX_CHARS_LIMIT + ";超限截断并标注,更多内容请按需多次抓取)");
        ObjectNode parameters = JsonNodeFactory.instance.objectNode();
        parameters.put("type", "object");
        parameters.set("properties", properties);
        parameters.putArray("required").add("url");
        return new ToolSpec(NAME,
                "抓取网页并转为纯文本(剥脚本/样式/标签)。用于查文档、issue、博客等外网内容;"
                        + "出网默认需确认。仅支持 http/https;环回/内网地址默认拒绝,确需内网可显式放行。",
                parameters, false, false);
    }

    @Override
    public ToolResult invoke(ToolContext ctx, JsonNode input) throws ToolException, IOException {
        String raw = input.path("url").asText("");
        if (raw.isBlank()) {
            throw new ToolException("url 不能为空。");
        }
        URI uri;
        try {
            uri = URI.create(raw.strip());
        } catch (RuntimeException e) {
            throw new ToolException("url 无法解析: " + raw);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new ToolException("仅支持 http/https,收到: " + (scheme.isEmpty() ? "(无 scheme)" : scheme));
        }
        int maxChars = input.path("maxChars").isIntegralNumber()
                ? input.path("maxChars").asInt(DEFAULT_MAX_CHARS)
                : DEFAULT_MAX_CHARS;
        maxChars = Math.min(Math.max(maxChars, 200), MAX_CHARS_LIMIT);

        // R502:SSRF 边界 —— 默认拒绝解析到环回/内网/链路本地地址的目标,重定向逐跳复检。
        // 云元数据端点(169.254.169.254)与本机服务是最常被试探的目标;内网企业 wiki 等
        // 确有需求的场景用系统属性 jcc.webfetch.allowPrivate=1 或环境变量
        // JCC_WEBFETCH_ALLOW_PRIVATE=1 显式放行(属性优先,与 jcc.home 同口径)。
        HttpResponse<InputStream> response = null;
        URI current = uri;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            if (!allowPrivateTargets()) {
                assertPublicHost(current);
            }
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(current)
                    .timeout(Duration.ofMillis(dev.jclaudecode.net.Timeouts.responseMillis()))
                    .header("user-agent", "jcc-webfetch/0.5")
                    .header("accept", "text/html,text/plain,application/json;q=0.9,*/*;q=0.5")
                    .GET()
                    .build();
            try {
                response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ToolException("抓取被中断。");
            } catch (IOException e) {
                throw new ToolException("抓取失败: " + e.getMessage()
                        + "(代理/超时可用 JCC_HTTP(S)_PROXY 与 JCC_API_*_TIMEOUT_MS 调整)");
            }
            int status = response.statusCode();
            if (status >= 300 && status < 400) {
                // R548(P3)：末跳(hop == MAX_REDIRECTS)必须单独报错，而不是让它落到下方
                // "HTTP 3xx: <body>" 的通用错误里。此前 `hop < MAX_REDIRECTS` 写进条件，
                // 末次 3xx 直接 break 出去，用户看到的是"HTTP 302"这种毫无信息量的提示，
                // 而类注释宣称的"每一跳都重新过 SSRF 校验"在末跳并未发生（没跟随、没校验）。
                if (hop >= MAX_REDIRECTS) {
                    closeQuietly(response.body());
                    throw new ToolException("重定向次数超过上限(" + MAX_REDIRECTS
                            + " 跳)，已停止跟随: " + current + " —— 可传更直接的最终地址");
                }
                String location = response.headers().firstValue("location").orElse(null);
                // 3xx 不读正文，排空关闭即可
                closeQuietly(response.body());
                if (location == null || location.isBlank()) {
                    throw new ToolException("HTTP " + status + "(重定向缺少 Location 头): " + current);
                }
                URI next = current.resolve(location);
                String nextScheme = next.getScheme() == null ? "" : next.getScheme().toLowerCase(Locale.ROOT);
                if (!"https".equals(nextScheme) && !"http".equals(nextScheme)) {
                    throw new ToolException("重定向到不支持的协议(仅 http/https): " + next);
                }
                // R548：https → http 降级拒绝（与 MCP 的 sameOriginEndpoint 同口径）。
                // 公网 https 站点被劫持/配置错误地跳到明文 http，会让正文在链路上可读可改，
                // 而 WebFetch 抓的往往是要喂给模型的文档 —— 被改过的正文等于提示注入入口。
                if ("https".equals(current.getScheme() == null ? "" : current.getScheme().toLowerCase(Locale.ROOT))
                        && "http".equals(nextScheme)) {
                    throw new ToolException("拒绝从 https 降级重定向到 http(明文传输可被篡改): "
                            + current + " -> " + next);
                }
                current = next;
                continue;
            }
            break;
        }
        // 流内空闲看门狗(审查批次 2 严重 1,与 notes/335 的 provider 侧同一手法):
        // .timeout(responseMillis) 只保护到**响应头**;BodyHandlers.ofInputStream()
        // 在收到头时就返回,之后正文没有任何超时能救。MAX_BODY_BYTES 只封顶**体积**,
        // 不封顶**时间** —— 服务端发完头再以极慢速度滴字节,既不超上限也不触发任何
        // 超时,工具就永久挂住,回合被拖死。这里让看门狗在空闲超时时从外部关流。
        long idle = dev.jclaudecode.net.Timeouts.idleMillis();
        InputStream body0 = dev.jclaudecode.net.IdleGuard.wrap(response.body(), idle);
        if (response.statusCode() >= 300) {
            String snippet = readSnippet(body0, idle);
            throw new ToolException("HTTP " + response.statusCode() + ": " + snippet);
        }
        String contentType = response.headers().firstValue("content-type").orElse("");
        String body = readBody(body0, idle);
        String text = isHtml(contentType) ? htmlToText(body) : body;
        if (text.isBlank()) {
            throw new ToolException("页面无可提取正文(content-type: " + contentType + ");"
                    + "可能是纯脚本渲染页,建议换可直出的源。");
        }
        String title = isHtml(contentType) ? extractTitle(body) : null;
        String head = (title == null || title.isBlank() ? "" : "标题: " + title + "\n")
                + "来源: " + response.uri() + "\n\n";
        String output = head + text;
        if (output.length() > maxChars) {
            // R548(P2)：走 safeCut —— 网页正文 emoji 密度高，按 char 下标切会劈开代理对，
            // 而这段文本直接作为 tool_result 发给模型（半个高位代理不可编码）。
            output = dev.jclaudecode.tool.TruncateService.safeCut(output, maxChars) + "\n…(超长已截断;"
                    + "可传更大的 maxChars,或用更具体的页面地址)";
        }
        return ToolResult.of(output);
    }

    private static boolean isHtml(String contentType) {
        return contentType.toLowerCase(Locale.ROOT).contains("html");
    }

    /**
     * 静默关闭一条响应流（R548）。
     *
     * <p>用在"不读正文、但必须归还连接"的地方：3xx 重定向的正文、重定向上限的末跳正文。
     * 与 {@code WebSearchTool.closeQuietly} 同口径 —— 这里已在不关心结果的分支上，
     * 关流失败既无法补救也没有可执行动作，记日志只会污染终端。
     *
     * @param in 待关闭的流；为 {@code null} 时无操作
     */
    private static void closeQuietly(InputStream in) {
        if (in == null) {
            return;
        }
        try {
            in.close();
        } catch (IOException ignored) {
            // 已在失败/降级路径上，关流失败无法补救
        }
    }

    /** R502:重定向跟随上限(与 HttpClient NORMAL 的默认上限同级)。 */
    static final int MAX_REDIRECTS = 5;

    /**
     * R502:是否放行内网目标。系统属性 {@code jcc.webfetch.allowPrivate} 优先
     * (进程内可设,测试/脚本用),其次环境变量 {@code JCC_WEBFETCH_ALLOW_PRIVATE}
     * (用户环境默认值)—— 与 {@code JccPaths.home} 的"属性 > 环境变量"同口径。
     */
    static boolean allowPrivateTargets() {
        String prop = System.getProperty("jcc.webfetch.allowPrivate");
        if (prop != null && !prop.isBlank()) {
            return prop.strip().equals("1");
        }
        return "1".equals(System.getenv("JCC_WEBFETCH_ALLOW_PRIVATE"));
    }

    /**
     * R502:校验目标主机的<b>全部</b>解析地址都不落在受限网段(逐个地址检查,
     * 多地址域名只要有一个落在内网即拒绝)。
     *
     * <p>覆盖网段:环回(127/8、::1)、链路本地(169.254/16、fe80::/10,含云元数据端点)、
     * 站点内(10/8、172.16/12、192.168/16)、未指定地址(0.0.0.0)、IPv6 唯一本地
     * (fc00::/7)、CGNAT(100.64/10)。
     *
     * <p>如实声明边界:本方法校验的是 DNS 解析结果,实际连接时 HttpClient 会再次解析,
     * DNS rebinding 的窄窗口依然存在 —— 这一层挡的是"直连内网/元数据端点"的常见形态,
     * 不声称完备;配合重定向逐跳复检,已覆盖最现实的绕过路径。
     */
    private static void assertPublicHost(URI uri) throws ToolException {
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new ToolException("url 缺少主机名,无法校验目标地址: " + uri);
        }
        java.net.InetAddress[] addresses;
        try {
            addresses = java.net.InetAddress.getAllByName(host);
        } catch (java.net.UnknownHostException e) {
            throw new ToolException("域名无法解析: " + host);
        }
        for (java.net.InetAddress addr : addresses) {
            if (isRestrictedAddress(addr)) {
                throw new ToolException("目标 " + host + " 解析到环回/内网/链路本地地址("
                        + addr.getHostAddress() + "),默认拒绝抓取 —— 这类地址可能指向本机服务"
                        + "或云元数据端点(169.254.169.254)。确需抓取内网资源时,设系统属性"
                        + " jcc.webfetch.allowPrivate=1 或环境变量 JCC_WEBFETCH_ALLOW_PRIVATE=1 显式放行。");
            }
        }
    }

    /** 环回 / 链路本地 / 站点内 / 未指定 / IPv6 唯一本地(fc00::/7)/ CGNAT(100.64/10)。 */
    static boolean isRestrictedAddress(java.net.InetAddress addr) {
        if (addr.isLoopbackAddress() || addr.isLinkLocalAddress()
                || addr.isAnyLocalAddress() || addr.isSiteLocalAddress()) {
            return true;
        }
        byte[] b = addr.getAddress();
        if (addr instanceof java.net.Inet6Address) {
            return b.length > 0 && (b[0] & 0xFE) == 0xFC; // fc00::/7 unique local
        }
        // R541(P1-2)：100.64.0.0/10（CGNAT，Tailscale 默认池）的前缀位是 01 —— 掩码 0xC0 后应等于
        // 0x40，旧写法 `== 128` 判的是 100.128–191（公网可路由段）：既没挡住 100.64/10，又误拦了公网。
        return b.length > 1 && (b[0] & 0xFF) == 100 && (b[1] & 0xC0) == 0x40; // 100.64.0.0/10
    }

    // 第 8 批:原 private static readLimitedText 已删除,统一走
    // BoundedReads.readStringAndClose(静默截断 + 读完关流)。关流语义与原来逐字一致,
    // 下方 catch 里的 IdleGuard.wasIdleClosed(in) 判定不受影响。

    /** 错误响应的摘要片段;把看门狗触发的关流翻译成明确错误,而不是裸 IOException。 */
    private static String readSnippet(InputStream in, long idleMillis) throws ToolException {
        try {
            return dev.jclaudecode.net.BoundedReads.readStringAndClose(in, 500, StandardCharsets.UTF_8);
        } catch (IOException e) {
            if (dev.jclaudecode.net.IdleGuard.wasIdleClosed(in)) {
                throw new ToolException("抓取中断:超过 " + idleMillis
                        + "ms 未收到新数据(可用 JCC_API_IDLE_TIMEOUT_MS 调整)。"
                        + "该地址可能是慢速/挂起的服务端。", e);
            }
            throw new ToolException("读取错误响应失败: " + e.getMessage(), e);
        }
    }

    /** 正文读取;同样把空闲超时翻译成可操作提示。 */
    private static String readBody(InputStream in, long idleMillis) throws ToolException {
        try {
            return dev.jclaudecode.net.BoundedReads.readStringAndClose(
                    in, MAX_BODY_BYTES, StandardCharsets.UTF_8);
        } catch (IOException e) {
            if (dev.jclaudecode.net.IdleGuard.wasIdleClosed(in)) {
                throw new ToolException("抓取中断:超过 " + idleMillis
                        + "ms 未收到新数据(可用 JCC_API_IDLE_TIMEOUT_MS 调整)。"
                        + "该地址可能是慢速/挂起的服务端。", e);
            }
            throw new ToolException("读取响应正文失败: " + e.getMessage(), e);
        }
    }

    private static String extractTitle(String html) {
        var matcher = Pattern.compile("(?is)<title[^>]*>(.*?)</title>").matcher(html);
        return matcher.find() ? decodeEntities(matcher.group(1)).strip() : null;
    }

    /**
     * 粗提取(类注释已声明不承诺保真):剥 script/style → 块级标签转行 → 剥剩余标签 →
     * 解码常用实体 → 折叠空行。
     */
    static String htmlToText(String html) {
        String s = SCRIPT.matcher(html).replaceAll(" ");
        s = STYLE.matcher(s).replaceAll(" ");
        s = BLOCK_END.matcher(s).replaceAll("\n");
        s = TAGS.matcher(s).replaceAll(" ");
        s = decodeEntities(s);
        s = MULTIPLE_BLANKS.matcher(s).replaceAll("\n\n");
        return s.strip();
    }

    /** 常用实体 + 数字/十六进制字符引用;未知实体保留原样(宁可显示 &xxx; 也不吞内容)。 */
    static String decodeEntities(String text) {
        if (!text.contains("&")) {
            return text;
        }
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c != '&') {
                sb.append(c);
                continue;
            }
            // R548(P3):扫描窗口必须先夹住 —— 实体名最长 10 字符,再远就不可能命中。
            // 此前 indexOf(';', i) 一直搜到文本末尾:一段含大量 '&' 却几乎无 ';' 的文本
            // (转义过的 HTML 很常见)会退化成 O(n²) —— 2MB 的响应体能把这行扫成几十秒。
            int windowEnd = Math.min(text.length(), i + 11);
            int semi = -1;
            for (int k = i + 1; k < windowEnd; k++) {
                if (text.charAt(k) == ';') {
                    semi = k;
                    break;
                }
            }
            if (semi < 0) {
                sb.append(c);
                continue;
            }
            String entity = text.substring(i + 1, semi);
            String decoded = namedEntity(entity);
            if (decoded == null && entity.startsWith("#")) {
                try {
                    int code = entity.startsWith("#x") || entity.startsWith("#X")
                            ? Integer.parseInt(entity.substring(2), 16)
                            : Integer.parseInt(entity.substring(1));
                    decoded = Character.isValidCodePoint(code) ? new String(Character.toChars(code)) : null;
                } catch (NumberFormatException ignored) {
                    // 保留原样
                }
            }
            sb.append(decoded == null ? "&" + entity + ";" : decoded);
            i = semi;
        }
        return sb.toString();
    }

    private static String namedEntity(String name) {
        return switch (name) {
            case "amp" -> "&";
            case "lt" -> "<";
            case "gt" -> ">";
            case "quot" -> "\"";
            case "apos" -> "'";
            case "nbsp" -> " ";
            case "mdash" -> "—";
            case "ndash" -> "–";
            case "hellip" -> "…";
            case "copy" -> "©";
            default -> null;
        };
    }
}
