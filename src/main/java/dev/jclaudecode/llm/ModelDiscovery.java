package dev.jclaudecode.llm;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/**
 * 模型发现(notes/327,学自 soloncode-ref ModelSpecService 的"远程拉取+失败静默"口径):
 * 从 OpenAI 兼容端点或 Anthropic 端点拉取可用模型列表。
 *
 * <p><b>零依赖</b>:JDK 内置 HttpClient;<b>失败即异常</b>:非 2xx/解析失败抛 IOException
 * 带状态码——发现是显式命令(/models)触发的增强能力,调用方报错提示即可,
 * /model 手工路径始终可用(与参照的静默回退等义:主流程不受影响)。</p>
 */
public final class ModelDiscovery {

    /** 拉取超时(秒):发现是显式操作,等待上限要明显小于对话请求。 */
    static final int TIMEOUT_SECONDS = 8;

    private ModelDiscovery() {
    }

    /**
     * 拉取模型 id 列表(排序去重)。
     *
     * @param baseUrl       端点根(如 https://api.openai.com 或自定义网关),尾部斜杠容忍
     * @param apiKey        鉴权密钥
     * @param anthropicStyle true=Anthropic 鉴权(x-api-key + anthropic-version);
     *                       false=OpenAI 兼容(Bearer)
     * @return 排序去重后的模型 id 列表
     * @throws IOException 网络/HTTP/解析失败(带状态码或原因)
     */
    public static List<String> list(String baseUrl, String apiKey, boolean anthropicStyle)
            throws IOException, InterruptedException {
        String root = baseUrl == null || baseUrl.isBlank()
                ? (anthropicStyle ? "https://api.anthropic.com" : "https://api.openai.com")
                : baseUrl.strip().replaceAll("/+$", "");
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(root + "/v1/models"))
                .timeout(Duration.ofSeconds(TIMEOUT_SECONDS))
                .GET();
        if (anthropicStyle) {
            builder.header("x-api-key", apiKey == null ? "" : apiKey);
            builder.header("anthropic-version", "2023-06-01");
        } else {
            builder.header("Authorization", "Bearer " + (apiKey == null ? "" : apiKey));
        }
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(dev.jclaudecode.net.Timeouts.connectMillis()))
                .proxy(dev.jclaudecode.net.ProxySettings.fromEnv())
                .build();
        HttpResponse<String> resp;
        try {
            resp = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        } catch (java.net.ConnectException | java.net.http.HttpTimeoutException e) {
            throw new IOException("模型列表拉取失败(网络/超时): " + e.getMessage(), e);
        }
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IOException("模型列表拉取失败: HTTP " + resp.statusCode()
                    + (resp.body() != null && resp.body().length() < 200
                    ? " — " + resp.body().strip() : ""));
        }
        return parseIds(resp.body());
    }

    /** 解析 {@code {"data":[{"id":"..."},...]}} 形态;缺 data/非对象视为空表。 */
    static List<String> parseIds(String json) {
        TreeSet<String> ids = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        try {
            com.fasterxml.jackson.databind.JsonNode root =
                    new com.fasterxml.jackson.databind.ObjectMapper().readTree(json);
            com.fasterxml.jackson.databind.JsonNode data = root == null ? null : root.get("data");
            if (data != null && data.isArray()) {
                for (com.fasterxml.jackson.databind.JsonNode item : data) {
                    com.fasterxml.jackson.databind.JsonNode id = item.get("id");
                    if (id != null && !id.asText().isBlank()) {
                        ids.add(id.asText().strip());
                    }
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("模型列表解析失败: " + e.getMessage(), e);
        }
        return new ArrayList<>(ids);
    }
}
