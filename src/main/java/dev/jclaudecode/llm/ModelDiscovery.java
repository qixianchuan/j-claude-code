package dev.jclaudecode.llm;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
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
     * @throws IOException 网络/HTTP/解析失败(带状态码或原因);
     *                     响应体不是合法 JSON 也走这里(见 {@link #parseIds})
     */
    public static List<String> list(String baseUrl, String apiKey, boolean anthropicStyle)
            throws IOException, InterruptedException {
        String root = baseUrl == null || baseUrl.isBlank()
                ? (anthropicStyle ? "https://api.anthropic.com" : "https://api.openai.com")
                : dirnameOf(baseUrl);
        // R543(P1-2)：URI.create 抛的是未检查的 IllegalArgumentException，而 /models 的调用方
        // 只 catch InterruptedException / IOException —— BASE_URL 写成 `api.openai.com/v1`（缺 scheme）、
        // 含空格或中文时，REPL 主循环无 RuntimeException 兜底，进程直接退出。
        // 同一方法下面（JSON 解析分支）早已为同样问题把 ISE 转成 IOException，URL 分支是漏网的那一处。
        java.net.URI uri;
        try {
            uri = java.net.URI.create(root + "/v1/models");
        } catch (IllegalArgumentException e) {
            throw new IOException("模型列表端点不是合法 URL: " + root
                    + " —— 需含 http:// 或 https:// 且不含空格/中文", e);
        }
        HttpRequest.Builder builder;
        try {
            builder = HttpRequest.newBuilder()
                    .uri(uri)
                    .timeout(Duration.ofSeconds(TIMEOUT_SECONDS))
                    .GET();
        } catch (IllegalArgumentException e) {
            // HttpRequest 对无 scheme 的 URI 也抛 IAE（同一族）
            throw new IOException("模型列表请求无法构造（URL 缺 scheme 或形态非法）: " + root, e);
        }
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
        // 第 13 批(OPEN-ITEMS §2.22):原 http.send(ofString) 把响应体读取封在 send 内 ——
        // HttpRequest.timeout(8s) 只保护到响应头,对端发完头后停住不发完 body 会无限阻塞。
        // 改走 sendAndRead:响应体读取受空闲看门狗约束,上限取 min(全局 idle, 本调用 8s) 与
        // 请求头超时同量级;全局 idle<=0(显式禁用看门狗)时保持旧口径不做空闲检测。
        long idle = dev.jclaudecode.net.Timeouts.idleMillis();
        long bodyIdle = idle <= 0 ? 0 : Math.min(idle, TIMEOUT_SECONDS * 1000L);
        dev.jclaudecode.net.BoundedBodyHandlers.BoundedResponse resp;
        try {
            // 第 8 批:模型列表响应同样走有界读取 —— 配错端点时可能返回整页 HTML 甚至
            // 无限流,裸 ofString 会把响应无上限读进堆。正常响应逐字不变,超限抛 IOException。
            resp = dev.jclaudecode.net.BoundedBodyHandlers.sendAndRead(client, builder.build(), bodyIdle);
        } catch (java.io.IOException e) {
            // ConnectException / HttpTimeoutException 及空闲超时/超限统一成可读的拉取失败
            throw new IOException("模型列表拉取失败(网络/超时): " + e.getMessage(), e);
        }
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IOException("模型列表拉取失败: HTTP " + resp.statusCode()
                    + (resp.body() != null && resp.body().length() < 200
                    ? " — " + resp.body().strip() : ""));
        }
        return parseIds(resp.body());
    }

    /**
     * 取端点根:去掉尾部斜杠,并去掉可能已存在的 {@code /v1}。
     *
     * <p><b>为什么必须去 {@code /v1}</b>(审查 §2.15,round 490):本仓把 {@code /v1}
     * 作为 base 的规范取值({@code OpenAICompatProvider.DEFAULT_BASE_URL}、
     * {@code .env.example}、notes/41 都是 {@code https://api.openai.com/v1}),
     * 而下面要拼的是 {@code <root>/v1/models} —— 不去重就变成 {@code /v1/v1/models},
     * 实测 404,于是 {@code /models} 恒失败。对照 {@code AnthropicProvider.endpointFor}
     * 早已处理这个后缀,这里是同一口径的漏网。
     *
     * @param baseUrl 用户配置的基址;允许为 null/空白
     * @return 不含尾斜杠、不含 {@code /v1} 后缀的端点根
     */
    static String dirnameOf(String baseUrl) {
        String trimmed = baseUrl == null ? "" : baseUrl.strip().replaceAll("/+$", "");
        if (trimmed.toLowerCase(java.util.Locale.ROOT).endsWith("/v1")) {
            trimmed = trimmed.substring(0, trimmed.length() - 3).replaceAll("/+$", "");
        }
        return trimmed;
    }

    /** 解析 {@code {"data":[{"id":"..."},...]}} 形态;缺 data/非对象视为空表。 */
    static List<String> parseIds(String json) throws IOException {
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
            // 审查 §2.18(round 490):原先抛 IllegalStateException(未检查)。
            // 调用方 Cli 的 /models 只 catch IOException/InterruptedException,
            // 于是网关返回 200 + 非 JSON(企业代理登录页是典型)时,未检查异常会
            // 穿透 REPL 主循环直接把进程打挂。解析失败本来就是 IO 语义的一部分。
            throw new IOException("模型列表解析失败(响应不是合法 JSON): "
                    + (json == null ? "(空响应)" : json.length() > 120 ? dev.jclaudecode.tool.TruncateService.safeCut(json, 120) + "…" : json), e);
        }
        return new ArrayList<>(ids);
    }
}
