package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * WebSearch 工具(notes/396,阶段十三 R467-468;候选池转正):
 * 关键词搜索——模型能自己查"某库最新版本/某报错的常见解法",不必让用户开浏览器。
 *
 * <p><b>端点可配</b>:默认 DuckDuckGo HTML 版(免 key);{@code JCC_WEBSEARCH_BASE_URL}
 * 可指向任意兼容端点(自建 SearXNG 等)——解析器按 DuckDuckGo HTML 形态做零依赖正则,
 * 换端点时输出形态可能退化但不崩溃。
 *
 * <p><b>权限定位</b>:readOnly=false——出网是敏感边界,与 WebFetch 同口径默认询问。
 *
 * <p><b>诚实边界</b>:正则解析 HTML 是粗提取,结果条数/字段以页面实际结构为准;
 * 解析不出结果时如实报告"无结构化结果",不编造。
 */
public final class WebSearchTool implements Tool {

    public static final String NAME = "WebSearch";
    /** 最多返回的结果条数。 */
    public static final int MAX_RESULTS = 8;

    private static final Pattern RESULT_LINK = Pattern.compile(
            "(?is)<a[^>]*class=\"[^\"]*result__a[^\"]*\"[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>");
    private static final Pattern SNIPPET = Pattern.compile(
            "(?is)<a[^>]*class=\"[^\"]*result__snippet[^\"]*\"[^>]*>(.*?)</a>");
    private static final Pattern UDDG = Pattern.compile("[?&]uddg=([^&]+)");
    private static final Pattern TAGS = Pattern.compile("<[^>]*>");
    private static final Pattern ENTITIES = Pattern.compile("&(#x?[0-9a-fA-F]+|[a-z]+);");

    private final HttpClient http;

    /** 生产:代理/超时复用既有基建。 */
    public WebSearchTool() {
        this(HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(dev.jclaudecode.net.Timeouts.connectMillis()))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .proxy(dev.jclaudecode.net.ProxySettings.fromEnv())
                .build());
    }

    /** 测试接缝:注入 HttpClient(指向本地 HttpServer)。 */
    WebSearchTool(HttpClient http) {
        this.http = http;
    }

    /** 搜索端点;JCC_WEBSEARCH_BASE_URL 可覆盖(自建 SearXNG 等)。 */
    static String endpoint() {
        String env = System.getenv("JCC_WEBSEARCH_BASE_URL");
        return env == null || env.isBlank()
                ? "https://html.duckduckgo.com/html/?q=" : env;
    }

    @Override
    public ToolSpec spec() {
        ObjectNode properties = JsonNodeFactory.instance.objectNode();
        ObjectNode query = properties.putObject("query");
        query.put("type", "string");
        query.put("description", "搜索关键词(支持引号短语与 site: 限定,由端点解释)");
        ObjectNode parameters = JsonNodeFactory.instance.objectNode();
        parameters.put("type", "object");
        parameters.set("properties", properties);
        parameters.putArray("required").add("query");
        return new ToolSpec(NAME,
                "网页搜索(免 key,默认 DuckDuckGo;JCC_WEBSEARCH_BASE_URL 可换自建端点)。"
                        + "返回标题/链接/摘要列表。查'最新版本号''报错常见解法'等时效性信息时优先使用;"
                        + "出网默认需确认。",
                parameters, false, false);
    }

    @Override
    public ToolResult invoke(ToolContext ctx, JsonNode input) throws ToolException, IOException {
        String query = input.path("query").asText("").strip();
        if (query.isEmpty()) {
            throw new ToolException("query 不能为空。");
        }
        URI uri = URI.create(endpoint() + java.net.URLEncoder.encode(query, StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder()
                .uri(uri)
                .timeout(Duration.ofMillis(dev.jclaudecode.net.Timeouts.responseMillis()))
                .header("user-agent", "jcc-websearch/0.7")
                .GET()
                .build();
        HttpResponse<byte[]> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("搜索被中断", e);
        }
        if (response.statusCode() != 200) {
            throw new ToolException("搜索端点返回 HTTP " + response.statusCode()
                    + "(端点: " + endpoint() + ")。可用 JCC_WEBSEARCH_BASE_URL 更换端点。");
        }
        String html = new String(response.body(), StandardCharsets.UTF_8);
        List<String[]> results = parseResults(html);
        if (results.isEmpty()) {
            return ToolResult.of("无结构化搜索结果(可能是端点形态不兼容、无匹配或被限流)。"
                    + "可换关键词重试,或用 WebFetch 直接抓取已知 URL。");
        }
        StringBuilder sb = new StringBuilder("搜索 \"").append(query).append("\" 的结果(前 ")
                .append(results.size()).append(" 条):\n");
        for (int i = 0; i < results.size(); i++) {
            sb.append(i + 1).append(". ").append(results.get(i)[0])
                    .append("\n   ").append(results.get(i)[1]);
            String snippet = results.get(i)[2];
            if (!snippet.isEmpty()) {
                sb.append("\n   ").append(snippet);
            }
            sb.append('\n');
        }
        return ToolResult.of(sb.toString());
    }

    /**
     * 零依赖解析:抽 DuckDuckGo HTML 版的结果(标题/链接/摘要)。
     * 包可见供单测(固定 HTML 样本,不联网)。
     *
     * @param html 端点响应体
     * @return [标题, 链接, 摘要] 数组列表(最多 {@link #MAX_RESULTS} 条)
     */
    static List<String[]> parseResults(String html) {
        List<String[]> out = new ArrayList<>();
        Matcher m = RESULT_LINK.matcher(html);
        List<String[]> links = new ArrayList<>();
        while (m.find() && links.size() < MAX_RESULTS) {
            String href = m.group(1);
            String title = stripTags(m.group(2));
            links.add(new String[]{title, realUrl(href)});
        }
        if (links.isEmpty()) {
            return out;
        }
        List<String> snippets = new ArrayList<>();
        Matcher s = SNIPPET.matcher(html);
        while (s.find() && snippets.size() < MAX_RESULTS) {
            snippets.add(stripTags(s.group(1)));
        }
        for (int i = 0; i < links.size(); i++) {
            String snippet = i < snippets.size() ? snippets.get(i) : "";
            out.add(new String[]{links.get(i)[0], links.get(i)[1], snippet});
        }
        return out;
    }

    /** 从 DuckDuckGo 跳转链接里解出真实 URL(uddg= 参数);非跳转形态原样返回。 */
    private static String realUrl(String href) {
        Matcher u = UDDG.matcher(href);
        if (u.find()) {
            try {
                return URLDecoder.decode(u.group(1), StandardCharsets.UTF_8);
            } catch (RuntimeException ignored) {
                // 解码失败原样返回
            }
        }
        return href;
    }

    /** 剥标签 + 解码常用实体 + 折叠空白(与 WebFetch 同口径的粗提取)。 */
    private static String stripTags(String html) {
        String t = TAGS.matcher(html).replaceAll("");
        t = ENTITIES.matcher(t).replaceAll(m -> switch (m.group(1)) {
            case "amp" -> "&";
            case "lt" -> "<";
            case "gt" -> ">";
            case "quot" -> "\"";
            case "nbsp" -> " ";
            default -> " ";
        });
        return t.replaceAll("\\s+", " ").strip();
    }
}
