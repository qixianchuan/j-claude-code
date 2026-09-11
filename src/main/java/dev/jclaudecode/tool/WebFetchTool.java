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
                .followRedirects(HttpClient.Redirect.NORMAL)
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
                        + "出网默认需确认。仅支持 http/https。",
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

        HttpRequest request = HttpRequest.newBuilder()
                .uri(uri)
                .timeout(Duration.ofMillis(dev.jclaudecode.net.Timeouts.responseMillis()))
                .header("user-agent", "jcc-webfetch/0.5")
                .header("accept", "text/html,text/plain,application/json;q=0.9,*/*;q=0.5")
                .GET()
                .build();
        HttpResponse<InputStream> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ToolException("抓取被中断。");
        } catch (IOException e) {
            throw new ToolException("抓取失败: " + e.getMessage()
                    + "(代理/超时可用 JCC_HTTP(S)_PROXY 与 JCC_API_*_TIMEOUT_MS 调整)");
        }
        if (response.statusCode() >= 300) {
            String snippet = readLimitedText(response.body(), 500);
            throw new ToolException("HTTP " + response.statusCode() + ": " + snippet);
        }
        String contentType = response.headers().firstValue("content-type").orElse("");
        String body = readLimitedText(response.body(), MAX_BODY_BYTES);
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
            output = output.substring(0, maxChars) + "\n…(超长已截断;"
                    + "可传更大的 maxChars,或用更具体的页面地址)";
        }
        return ToolResult.of(output);
    }

    private static boolean isHtml(String contentType) {
        return contentType.toLowerCase(Locale.ROOT).contains("html");
    }

    /** 限量读流并转文本(超限部分丢弃——我们只承诺前 max 字节可用)。 */
    private static String readLimitedText(InputStream in, long max) throws IOException {
        try (in) {
            byte[] buf = in.readNBytes((int) Math.min(max, Integer.MAX_VALUE));
            return new String(buf, StandardCharsets.UTF_8);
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
            int semi = text.indexOf(';', i);
            if (semi < 0 || semi - i > 10) {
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
