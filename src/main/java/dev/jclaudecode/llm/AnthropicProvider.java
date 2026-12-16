package dev.jclaudecode.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import dev.jclaudecode.net.BoundedReads;
import dev.jclaudecode.tool.ToolSpec;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Anthropic Messages API 适配器(ADR-002 的 ChatProvider 实现)。
 *
 * 说明:
 * - 请求体组装(含工具 input_schema 序列化)在本类完成,不泄漏到业务层;
 *   中立消息 JSON(role/content)与 Anthropic 请求形态兼容,直接复用。
 * - SSE 解析要点(notes/01):content_block_start / content_block_delta /
 *   content_block_stop / message_delta;tool_use 的 input 由 input_json_delta
 *   分片累积,block 结束才能整体解析。
 *
 * <p><b>SSE 事件各自的作用</b>:
 * <ul>
 *   <li>{@code content_block_start}:开一个新块(带 index 与初始内容),后续增量按 index 归位;</li>
 *   <li>{@code content_block_delta}:真正的增量 —— 文本片段(text_delta)、思考片段
 *       (thinking_delta)或工具入参的 JSON 碎片(input_json_delta)。Anthropic 不保证按完整
 *       JSON 切分,所以必须把 {@code partial_json} 逐片拼起来(见 BlockBuilder),
 *       在块结束后一次性解析,中途解析必然失败;</li>
 *   <li>{@code message_delta}:本帧携带 {@code stop_reason}(end_turn / tool_use …),
 *       是决定循环是否继续的唯一依据;</li>
 *   <li>{@code message_stop}:流结束。本实现不依赖它做收尾 —— 循环读到流末(EOF)即统一
 *       按 index 排序产出所有块,因此即使对端漏发该帧也能正常结束。</li>
 * </ul>
 *
 * <p>协作方:由 {@link Providers} 工厂创建,被 {@code AgentLoop} 通过 {@link ChatProvider} 接口调用。
 * 注意本类<b>没有</b>接 {@link WithRetry}:HTTP 失败会直接以 IOException 抛出。
 */
public final class AnthropicProvider implements ChatProvider {

    public static final String DEFAULT_MODEL = "claude-sonnet-4-6";
    private static final String API_URL = "https://api.anthropic.com/v1/messages";
    private static final String API_VERSION = "2023-06-01";

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

    private final String apiKey;
    private final String model;
    private final HttpClient http;
    /** 提示词缓存断点开关(notes/364):JCC_PROMPT_CACHE=1 时为 true,默认关。 */
    private final boolean promptCache;
    /** 请求端点(notes/33 D1):生产默认 {@code API_URL},测试注入本地 HttpServer 地址。 */
    private final URI endpoint;

    private AnthropicProvider(String apiKey, String model) {
        this(URI.create(API_URL), apiKey, model);
    }

    /**
     * 端点解析(notes/318 D1,round 378):ANTHROPIC_BASE_URL → Messages 端点。
     * 兼容三种写法:主机根(补 /v1/messages)、已含 /v1(补 /messages)、完整 /messages 端点;
     * null/空白回落官方 {@link #API_URL}。OpenAI 侧 OPENAI_BASE_URL 先例(同类配置对称)。
     *
     * @param base 自定义端点根;可为 null
     * @return 完整 Messages 端点 URI
     */
    static URI endpointFor(String base) {
        if (base == null || base.isBlank()) {
            return URI.create(API_URL);
        }
        String b = base.strip();
        while (b.endsWith("/")) {
            b = b.substring(0, b.length() - 1);
        }
        if (b.endsWith("/messages")) {
            return URI.create(b);
        }
        if (b.endsWith("/v1")) {
            return URI.create(b + "/messages");
        }
        return URI.create(b + "/v1/messages");
    }

    /**
     * 测试接缝(notes/33 D1):包私有构造器,URL/HttpClient/key/model 全部可注入。
     * 生产路径仍走 {@link #create}/{@link #fromEnv}(默认 URL 与客户端);
     * 同包测试可用本地 HttpServer 全链路验证错误/重试行为。
     *
     * @param url   请求端点(如 {@code http://127.0.0.1:PORT/messages})
     * @param client 注入的 HttpClient(超时/连接可配)
     * @param apiKey API key(可为空,服务器侧校验)
     * @param model  模型名;null 或空白时回退 {@link #DEFAULT_MODEL}
     */
    AnthropicProvider(URI url, HttpClient client, String apiKey, String model) {
        this(url, client, apiKey, model, promptCacheEnabled(System.getenv()));
    }

    /**
     * 全参构造器(notes/364,阶段十 G53):缓存开关可注入,同包测试可显式开关而不依赖环境。
     *
     * @param url         请求端点
     * @param client      注入的 HttpClient
     * @param apiKey      API key(可为空,服务器侧校验)
     * @param model       模型名;null 或空白时回退 {@link #DEFAULT_MODEL}
     * @param promptCache 是否挂提示词缓存断点(生产路径由 {@link #promptCacheEnabled} 从环境读取)
     */
    AnthropicProvider(URI url, HttpClient client, String apiKey, String model, boolean promptCache) {
        this.endpoint = url;
        this.apiKey = apiKey;
        this.model = model == null || model.isBlank() ? DEFAULT_MODEL : model;
        this.http = client;
        this.promptCache = promptCache;
    }

    /**
     * 提示词缓存开关(notes/364):{@code JCC_PROMPT_CACHE=1} 开启,其余(含未设置)关闭。
     *
     * <p>为什么默认关:缓存断点是"多发的字段",严格网关可能因未知字段直接 400
     * (与 notes/337 的 {@code stream_options} 同一先例)——不能把既有可用配置搞挂;
     * 官方端点建议显式开启。
     *
     * @param env 环境变量表(测试可注入)
     * @return 是否启用缓存断点
     */
    static boolean promptCacheEnabled(Map<String, String> env) {
        return "1".equals(env.get("JCC_PROMPT_CACHE"));
    }

    /**
     * 直接用工房参数创建实例。
     *
     * @param apiKey Anthropic API key({@code sk-ant-...})
     * @param model  模型名;null 或空白时回退 {@link #DEFAULT_MODEL}
     * @return 新的 Provider 实例
     */
    public static AnthropicProvider create(String apiKey, String model) {
        return new AnthropicProvider(apiKey, model);
    }

    /**
     * 从环境变量构建;缺少 ANTHROPIC_API_KEY 时抛出可读错误(等价于 {@code fromEnv(null)})。
     *
     * @return 新的 Provider 实例
     * @throws IllegalStateException ANTHROPIC_API_KEY 缺失或为空白
     */
    public static AnthropicProvider fromEnv() {
        return fromEnv(null);
    }

    /**
     * 从环境变量构建,modelOverride 非空时覆盖 ANTHROPIC_MODEL(--model 旗标,notes/14 D1)。
     *
     * @param modelOverride CLI {@code --model} 指定的模型名;null 或空白表示不覆盖
     * @return 新的 Provider 实例
     * @throws IllegalStateException 环境变量 ANTHROPIC_API_KEY 缺失或为空白
     */
    public static AnthropicProvider fromEnv(String modelOverride) {
        String key = System.getenv("ANTHROPIC_API_KEY");
        if (key == null || key.isBlank()) {
            throw new IllegalStateException("ANTHROPIC_API_KEY 未设置。export ANTHROPIC_API_KEY=sk-ant-... 后重试。");
        }
        String model = (modelOverride == null || modelOverride.isBlank())
                ? System.getenv("ANTHROPIC_MODEL")
                : modelOverride;
        // 自定义端点(notes/318 D1,round 378):ANTHROPIC_BASE_URL(中转/代理网关),与 OPENAI_BASE_URL 对称
        URI endpoint = endpointFor(System.getenv("ANTHROPIC_BASE_URL"));
        return new AnthropicProvider(endpoint, key, model);
    }

    /**
     * 指定端点构建(notes/318 D1,round 378):private 主构造的带端点形态,复用测试注入构造器建默认 HttpClient。
     *
     * @param endpoint Messages 端点 URI
     * @param apiKey   Anthropic API key
     * @param model    模型名;null 或空白时回退 {@link #DEFAULT_MODEL}
     * @return 新的 Provider 实例
     */
    private AnthropicProvider(URI endpoint, String apiKey, String model) {
        // 代理(notes/334):统一注入 JDK ProxySelector,未配置时回落 JVM 默认选择器
        this(endpoint, HttpClient.newBuilder().connectTimeout(Duration.ofMillis(dev.jclaudecode.net.Timeouts.connectMillis()))
                .proxy(dev.jclaudecode.net.ProxySettings.fromEnv()).build(), apiKey, model);
    }

    /**
     * 供应商标识:{@code id} 固定为 {@code anthropic},展示名与模型名取自构造参数。
     *
     * @return 本实例的标识信息
     */
    @Override
    public ProviderInfo info() {
        return new ProviderInfo("anthropic", "Anthropic (" + model + ")", model);
    }

    /**
     * 发起一次流式 Messages 调用,读完整个 SSE 流后返回完整结果。
     *
     * <p>全过程同步阻塞:{@link HttpClient} 连接超时 30 秒、整体请求超时 10 分钟;
     * 文本增量通过 listener 实时吐出,但最终内容块要等流读完才可用。
     *
     * @param request  系统提示 + 消息历史 + 工具定义 + 输出上限;system 为空时不发送该字段
     * @param listener 文本增量回调(可为 null);流读完时还会收到一次 onTurnFinished
     * @return 本轮 assistant 的内容块与停因;停因为 {@code tool_use} 表示模型在等工具结果
     * @throws IOException          非 2xx 响应(消息里含状态码与截断后的响应体)、
     *                              网络错误或流读取错误。当前不做重试,需调用方自行处理
     * @throws InterruptedException 请求或读流期间线程被中断
     */
    @Override
    public AssistantTurn stream(TurnRequest request, ChatProvider.Listener listener)
            throws IOException, InterruptedException {

        ObjectNode body = NODES.objectNode();
        body.put("model", model);
        // 扩展思考(notes/386,阶段十一 G75):/effort 或 JCC_REASONING_EFFORT 设置后,
        // Anthropic 侧把强度映射成 thinking.budget_tokens(openai 侧走 reasoning_effort,
        // 两家方言各表一支,由 ModelDialect 分流)
        Integer thinkingBudget = ModelDialect.anthropicThinkingBudget(model);
        if (thinkingBudget != null) {
            // 官方要求 budget_tokens < max_tokens:预算超出时提升上限而不是静默不发,
            // 否则"设了强度却没生效"会变成又一处静默降级
            int maxTokens = Math.max(request.maxTokens(), thinkingBudget + 2048);
            body.put("max_tokens", maxTokens);
            ObjectNode thinking = NODES.objectNode();
            thinking.put("type", "enabled");
            thinking.put("budget_tokens", thinkingBudget);
            body.set("thinking", thinking);
        } else {
            body.put("max_tokens", request.maxTokens());
        }
        body.put("stream", true);
        if (request.system() != null && !request.system().isBlank()) {
            if (promptCache) {
                // 提示词缓存断点①(notes/364):system 由字符串升级为单块数组并挂 cache_control——
                // 官方协议允许两种形态,网关按数组解析是标准行为
                ObjectNode sysBlock = NODES.objectNode();
                sysBlock.put("type", "text");
                sysBlock.put("text", request.system());
                sysBlock.set("cache_control", cacheControl());
                body.set("system", NODES.arrayNode().add(sysBlock));
            } else {
                body.put("system", request.system());
            }
        }
        // Jackson 2.16+ 弃用 ObjectNode#put(String, JsonNode),语义等价替代为 set(...)
        ArrayNode apiMessages = toApiMessages(request.messages());
        body.set("messages", apiMessages);
        ArrayNode tools = toAnthropicTools(request.tools());
        if (tools.size() > 0) {
            if (promptCache) {
                // 断点②:最后一个 tool 定义——工具 schema 在会话内恒定,是前缀的一部分
                ((ObjectNode) tools.get(tools.size() - 1)).set("cache_control", cacheControl());
            }
            body.set("tools", tools);
        }
        if (promptCache) {
            markLastMessageBlock(apiMessages);
        }

        HttpRequest httpRequest = HttpRequest.newBuilder()
                .uri(endpoint)
                // 等响应头超时(notes/335):沿用既有 10 分钟默认,但改为可配
                .timeout(Duration.ofMillis(dev.jclaudecode.net.Timeouts.responseMillis()))
                .header("content-type", "application/json")
                .header("x-api-key", apiKey)
                .header("anthropic-version", API_VERSION)
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();

        // 第 11 批(OPEN-ITEMS §1.2):取消检查统一取自 listener.isCancelled()(始终非中断标志)。
        java.util.function.BooleanSupplier cancelCheck = () -> listener != null && listener.isCancelled();
        // 「等响应头」窗口 (a):sendAsync + 轮询取消;命中即 cancel(true) 并抛 CancellationException
        HttpResponse<InputStream> response = dev.jclaudecode.net.CancellableHttp.sendAwaitingCancel(
                http, httpRequest, cancelCheck);
        if (response.statusCode() >= 300) {
            // 审查修复:错误路径此前读 800 字节后不关响应流,连接无法归还连接池
            // (重试时每轮至多泄漏一条);try-with-resources 显式关闭。
            // 第 12 批(OPEN-ITEMS §2.21):错误响应体读取此前是裸的 —— 网关发完 4xx/5xx 响应头后
            // 卡住不发完 body 时 readDiagnostic 会无限阻塞,且这里没有 IdleGuard,取消也无效。
            // 与正常 SSE 路径同口径套上「空闲看门狗 + 取消轮询」(流仍由 try-with-resources 关闭)。
            long errIdle = dev.jclaudecode.net.Timeouts.idleMillis();
            InputStream guardedErr = dev.jclaudecode.net.IdleGuard.wrap(response.body(), errIdle, cancelCheck);
            String errorBody;
            try (InputStream errIn = guardedErr) {
                errorBody = BoundedReads.readDiagnostic(errIn, 800, StandardCharsets.UTF_8);
            }
            if (dev.jclaudecode.net.IdleGuard.wasCancelledClosed(guardedErr)) {
                throw new java.util.concurrent.CancellationException("用户取消了本轮");
            }
            if (dev.jclaudecode.net.IdleGuard.wasIdleClosed(guardedErr)) {
                errorBody = "(读取错误响应体超时:超过 " + errIdle + "ms 未收到新数据)";
            }
            Map<String, String> hdrs = response.headers().map().entrySet().stream()
                    .collect(java.util.stream.Collectors.toMap(
                            Map.Entry::getKey, e -> String.join("; ", e.getValue()), (a, b) -> a));
            throw new HttpStatusException(response.statusCode(), hdrs,
                    errorBody.length() > 500 ? dev.jclaudecode.tool.TruncateService.safeCut(errorBody, 500) + "…" : errorBody);
        }
        // R491(审查 §2.13):200 但 Content-Type 不是 SSE —— 典型是代理的登录页/拦截页。
        // 此前会一路读到 EOF、一个 data: 帧都没有,最终当成"模型回了空答复"静默落盘。
        // R517(整体审查):guard 抛异常时响应流尚未进入 try-with-resources —— 必须先关再抛,
        // 否则每次尝试泄漏一条 keep-alive 连接(与下方 >=300 分支同型,那里已修)。
        try {
            EventStreamGuard.requireEventStream(response);
        } catch (StreamIncompleteException e) {
            try (InputStream leak = response.body()) {
                // 仅关闭;不消费(拦截页内容无价值)
            } catch (IOException ignored) {
                // 关不上:连接最终由 HttpClient 空闲回收
            }
            throw e;
        }

        // 流内空闲看门狗(notes/335):只设 .timeout 挡不住"流开始了但网关再也不推数据",
        // 这里让看门狗在空闲超时时从外部关流,把永久挂死变成可报错的超时。
        // 第 11 批(OPEN-ITEMS §1.2):同一看门狗同时轮询取消 —— 覆盖「首字节未到」(b) 与
        // 「帧间空隙」(c) 两个 readLine 阻塞窗口;取消时关流并保持中断标志不动。
        long idle = dev.jclaudecode.net.Timeouts.idleMillis();
        InputStream in = dev.jclaudecode.net.IdleGuard.wrap(response.body(), idle, cancelCheck);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            return consumeSse(reader, listener);
        } catch (IOException e) {
            if (dev.jclaudecode.net.IdleGuard.wasCancelledClosed(in)) {
                throw new java.util.concurrent.CancellationException("用户取消了本轮");
            }
            if (dev.jclaudecode.net.IdleGuard.wasIdleClosed(in)) {
                throw new IOException("模型响应中断:超过 " + idle
                        + "ms 未收到新数据(可用 JCC_API_IDLE_TIMEOUT_MS 调整)", e);
            }
            throw e;
        } finally {
            try {
                in.close();
            } catch (IOException ignore) {
                // 关流失败无需掩盖主异常
            }
        }
    }

    private static ArrayNode toApiMessages(List<Message> messages) {
        ArrayNode array = NODES.arrayNode();
        for (Message message : messages) {
            array.add(message.toJsonNode());
        }
        return array;
    }

    private static ArrayNode toAnthropicTools(List<ToolSpec> specs) {
        ArrayNode array = NODES.arrayNode();
        if (specs == null) {
            return array;
        }
        for (ToolSpec spec : specs) {
            ObjectNode tool = NODES.objectNode();
            tool.put("name", spec.name());
            if (spec.description() != null && !spec.description().isBlank()) {
                tool.put("description", spec.description());
            }
            tool.set("input_schema", spec.parameters());
            array.add(tool);
        }
        return array;
    }

    /** cache_control 断点值(notes/364):ephemeral 是当前唯一类型,5 分钟 TTL 由服务端语义决定。 */
    private static ObjectNode cacheControl() {
        return NODES.objectNode().put("type", "ephemeral");
    }

    /**
     * 提示词缓存断点③(notes/364):最后一条消息的最后一个内容块挂 cache_control——
     * 让"截至本轮的对话历史"成为可命中前缀;下一轮历史变长,新增部分走本轮断点之后的增量。
     *
     * <p>防御式处理:content 不是数组、为空、末块不是对象时静默跳过——
     * 缓存是优化,不能因为结构断言失败把请求搞挂。
     *
     * @param messages 已装配的消息数组(直接在其上打断点)
     */
    private static void markLastMessageBlock(ArrayNode messages) {
        if (messages.isEmpty()) {
            return;
        }
        JsonNode last = messages.get(messages.size() - 1);
        JsonNode content = last.path("content");
        if (!content.isArray() || content.isEmpty()) {
            return;
        }
        JsonNode lastBlock = content.get(content.size() - 1);
        if (lastBlock.isObject()) {
            ((ObjectNode) lastBlock).set("cache_control", cacheControl());
        }
    }

    /**
     * 逐行消费 SSE:仅依赖 data: 里的 JSON type 字段,不依赖 event: 行名。
     *
     * <p>不依赖 {@code event:} 行是刻意的:不同网关对 event 行的命名与发送与否并不一致,
     * 而 {@code data:} 里的 {@code type} 才是协议保证的判别依据,按它分派最稳。
     *
     * @param reader   SSE 流
     * @param listener 文本增量回调(可为 null)
     * @return 本轮完整结果(内容块按 index 排序 + 停因)
     * @throws IOException 读流失败或 JSON 帧结构异常到无法继续(单个坏帧会被跳过而非抛出)
     */
    private AssistantTurn consumeSse(BufferedReader reader, ChatProvider.Listener listener) throws IOException {
        Map<Integer, BlockBuilder> builders = new LinkedHashMap<>();
        String stopReason = null;
        // SSE error 帧信息必须是局部变量(实测缺陷):若做成实例字段,会跨 stream() 调用残留 ——
        // 上一轮流出现过 error 帧(即使 blocks 非空未抛异常)后,下一轮正常但内容为空的流
        // 会被残留值误判,抛出伪造的 "Anthropic SSE error" IOException 直接报给用户;
        // 并发调用时还会互相污染。局部变量随流传递,天然隔离。
        String sseErrorType = null;
        String sseErrorMessage = null;
        // R491(审查 §2.13):终止哨兵是否到达。缺它 + 无内容 + 无停因 = 流被截断/网关异常响应,
        // 不能当成"模型回了空答复"。
        boolean sawMessageStop = false;
        // 用量(notes/337):input 在 message_start 的 message.usage 里,output 在 message_delta 的
        // usage 里(增量式,需累加)。仍是局部变量,理由同上面的 SSE error:避免跨调用残留。
        int usageInput = -1;
        int usageOutput = -1;
        // 缓存 token(notes/364):message_start 与 message_delta 都可能携带;与 input 互不包含
        int usageCacheRead = -1;
        int usageCacheCreation = -1;

        String line;
        while ((line = reader.readLine()) != null) {
            // R456(G84):协作式取消——每帧检查一次,取消时抛 CancellationException,
            // try-with-resources 关闭响应流;已产增量由 AgentLoop 的跟踪监听器保留
            if (listener != null && listener.isCancelled()) {
                throw new java.util.concurrent.CancellationException("用户取消了本轮");
            }
            if (line.isBlank() || line.startsWith(":")) {
                continue;
            }
            if (!line.startsWith("data:")) {
                continue; // event: 行,忽略
            }
            String json = line.substring("data:".length()).trim();
            if (json.isEmpty() || "ping".equals(json)) {
                continue;
            }
            JsonNode data;
            try {
                data = MAPPER.readTree(json);
            } catch (IOException parseError) {
                continue; // 容错:跳过无法解析的帧
            }
            if (data == null) {
                continue;
            }
            String type = data.path("type").asText();
            switch (type) {
                case "message_start", "message_stop", "ping" -> {
                    if ("message_stop".equals(type)) {
                        sawMessageStop = true; // R491:流完成度标记
                    }
                    // message_start 只带空 message 壳;message_stop 只是结束信号;
                    // ping 为保活帧。
                    // 唯一有用的部分是 message_start 里的 usage.input_tokens(输入侧用量)
                    JsonNode startUsage = data.path("message").path("usage");
                    if (startUsage.has("input_tokens")) {
                        usageInput = startUsage.path("input_tokens").asInt(usageInput);
                    }
                    if (startUsage.has("cache_read_input_tokens")) {
                        usageCacheRead = startUsage.path("cache_read_input_tokens").asInt(usageCacheRead);
                    }
                    if (startUsage.has("cache_creation_input_tokens")) {
                        usageCacheCreation = startUsage.path("cache_creation_input_tokens").asInt(usageCacheCreation);
                    }
                }
                case "error" -> {
                    // SSE error 帧携带结构化错误信息(notes/32 D4):
                    // error.type(如 overloaded_error/rate_limit_error) + error.message;
                    // 若之后连接关闭,错误仍会通过 HttpStatusException 暴露;
                    // 但提前提取可给出更精确的重试判定信息。
                    String errorType = data.path("error").path("type").asText("unknown");
                    String errorMsg = data.path("error").path("message").asText("");
                    sseErrorType = errorType;
                    sseErrorMessage = errorMsg;
                }
                // message_delta 是唯一携带 stop_reason 的帧:它决定 AgentLoop 是结束还是继续调工具,
                // 必须保留最后一次取值(某些实现会先发 null 再发真值,故用 asText(stopReason) 兜底)。
                case "message_delta" -> {
                    stopReason = data.path("delta").path("stop_reason").asText(stopReason);
                    // 输出侧用量在这帧里(审查修复:官方协议中 message_delta.usage.output_tokens
                    // 是**累计值**而非增量;此前按增量累加,网关/兼容实现多帧上报时会重复累计,
                    // /usage 虚高、预算熔断提前。取已见最大值:对官方"累计"口径即取最后一次,
                    // 对误发增量的实现也只会少记不会多记——预算方向宁可偏保守)。
                    JsonNode deltaUsage = data.path("usage");
                    if (deltaUsage.has("output_tokens")) {
                        int cumulative = deltaUsage.path("output_tokens").asInt(0);
                        usageOutput = Math.max(usageOutput < 0 ? 0 : usageOutput, cumulative);
                        // R466:实时输出用量回调(TUI 状态栏增量显示)
                        if (listener != null && usageOutput > 0) {
                            listener.onOutputUsage(usageOutput);
                        }
                    }
                    if (deltaUsage.has("input_tokens")) {
                        usageInput = deltaUsage.path("input_tokens").asInt(usageInput);
                    }
                    if (deltaUsage.has("cache_read_input_tokens")) {
                        usageCacheRead = deltaUsage.path("cache_read_input_tokens").asInt(usageCacheRead);
                    }
                    if (deltaUsage.has("cache_creation_input_tokens")) {
                        usageCacheCreation = deltaUsage.path("cache_creation_input_tokens").asInt(usageCacheCreation);
                    }
                }
                case "content_block_start" -> {
                    // R546(P3-1)：index 缺失不能当 0 用（见下方 delta 分支同一问题的详细说明）。
                    int index = requireIndex(data);
                    if (index >= 0) {
                        JsonNode block = data.path("content_block");
                        builders.put(index, new BlockBuilder(block.path("type").asText(), block));
                    }
                }
                // 增量帧:文本/思考直接追加,工具入参的 partial_json 逐片累积,
                // 都不在收到帧时解析(见 BlockBuilder.toBlock)。index 缺失的增量直接丢弃。
                case "content_block_delta" -> {
                    // R546(P3-1)：上面这行注释一直写着“直接丢弃”，但实现是 `asInt()` ——
                    // 字段缺失时它返回 **0**，于是网关省略 index 的多块响应会把 block-1 的
                    // `input_json_delta` 静默拼进 block-0 的 tool_use 入参：工具拿到别人的参数，
                    // 而流解析层不报任何东西（比报错更难查）。现按注释的字面语义真正丢弃 + 告警。
                    int index = requireIndex(data);
                    if (index >= 0) {
                        BlockBuilder builder = builders.get(index);
                        if (builder != null) {
                            builder.applyDelta(data.path("delta"), listener);
                        }
                    }
                }
                case "content_block_stop" -> {
                    // 块在此结束,但刻意不在这里解析产出:块结束帧本身不带内容,
                    // 而后续仍有 message_delta 需要记录,统一在流结束后按 index 排序产出,
                    // 才能保证内容块顺序与模型生成顺序一致。
                }
                default -> {
                    // 未知帧,忽略
                }
            }
        }

        List<ContentBlock> blocks = new ArrayList<>();
        List<Integer> indexes = new ArrayList<>(builders.keySet());
        indexes.sort(Comparator.naturalOrder());
        for (int index : indexes) {
            ContentBlock block = builders.get(index).toBlock();
            if (block != null) {
                blocks.add(block);
            }
        }
        // SSE error 帧后置检查(notes/32 D4;round 400 改为结构化异常):
        // 若流中有 error 帧但未产生有效 content,抛出 SseStreamException 触发重试
        // (overloaded/rate_limit)。此前这里抛纯文本 IOException,而 WithRetry 对非
        // HttpStatusException 只做网络关键词匹配("Anthropic SSE error: [...]"一个都不含),
        // 导致 overloaded_error 这类最该退避重试的错误反而一次都不重试(外部 review P1)。
        if (sseErrorType != null && !sseErrorType.isEmpty() && blocks.isEmpty()) {
            throw new SseStreamException(sseErrorType, sseErrorMessage);
        }
        // R491(审查 §2.13):流没正常收尾,且什么都没产出来 —— 这是失败,不是"空答复"。
        // 三个条件缺一不可:有 message_stop(正常结束)/ 有内容(截断但有部分文本,照常返回)/
        // 有 stop_reason(说明 message_delta 到了,流基本完整)任一成立就不判为截断,
        // 以免把合法的空响应(如仅 thinking 被过滤)误报成网络故障。
        if (!sawMessageStop && blocks.isEmpty() && sseErrorType == null && stopReason == null) {
            throw new StreamIncompleteException(
                    "未收到 message_stop,且本轮没有内容也没有停因 —— "
                            + "连接可能在响应中途断开,或网关返回了非 SSE 响应。");
        }

        AssistantTurn turn = new AssistantTurn(blocks, stopReason,
                new Usage(usageInput, usageOutput, usageCacheRead, usageCacheCreation));
        if (listener != null) {
            listener.onTurnFinished(turn);
        }
        return turn;
    }

    /** 已就“index 缺失”告警过（只提一次，避免逐帧刷屏）。 */
    private static final java.util.concurrent.atomic.AtomicBoolean MISSING_INDEX_WARNED =
            new java.util.concurrent.atomic.AtomicBoolean();

    /**
     * 取流帧的块下标；缺失时返回 -1 并告警（R546 / P3-1）。
     *
     * <p>不能写 `path("index").asInt()`：字段缺失时它**静默返回 0**，会把不属于 block-0 的内容
     * 归到第一个块上 —— 那是“工具拿到别人的入参”而不是一个错误，且不会有任何报错。
     *
     * <p>包内可见（不注 private）：便于用**纯函数**用例钉住“缺 index ⇒ 返回 -1”这条语义。
     * SSE 夹具式用例对它没有证成力（本会话实测：即便把早退去掉，夹具拼出的入参仍能被
     * Jackson “取首个值 + 忽略尾随”掩盖过去，用例假绿），故不拿端到端用例充数。
     */
    static int requireIndex(JsonNode data) {
        JsonNode idx = data.get("index");
        if (idx == null || !idx.isNumber()) {
            if (MISSING_INDEX_WARNED.compareAndSet(false, true)) {
                System.err.println("[警告] Anthropic 流帧缺少数字 index，该帧已丢弃"
                        + "（不再归到 block 0，否则会把入参碎片静默拼到第一个工具调用上）");
            }
            return -1;
        }
        return idx.asInt();
    }

    /** 一个内容块的累积器:文本/思考直接拼字符串;tool_use 拼 input JSON 片段。 */
    private static final class BlockBuilder {
        private final String type;
        private final String id;
        private final String name;
        private final StringBuilder text = new StringBuilder();
        private final StringBuilder thinking = new StringBuilder();
        // R543(P0-1)：扩展思考的加密签名。官方契约：多轮与 tool-use 回传时必须原样带回，
        // 丢了它第二轮起就是 400 invalid_request_error（不可重试 → 会话内永久卡死）。
        // 此前 signature_delta 落到 default 被静默丢弃，全仓 `signature` 0 命中。
        private final StringBuilder signature = new StringBuilder();
        private String redactedData;          // redacted_thinking 的不透明密文（同样需原样回传）
        private final StringBuilder inputJson = new StringBuilder();
        private boolean inputStarted;

        BlockBuilder(String type, JsonNode startBlock) {
            this.type = type;
            switch (type) {
                case "text" -> {
                    this.id = null;
                    this.name = null;
                    text.append(startBlock.path("text").asText(""));
                }
                case "thinking" -> {
                    this.id = null;
                    this.name = null;
                    thinking.append(startBlock.path("thinking").asText(""));
                    // 部分实现会在 start 帧就给出 signature（其余靠 signature_delta 补齐）
                    signature.append(startBlock.path("signature").asText(""));
                }
                case "redacted_thinking" -> {
                    this.id = null;
                    this.name = null;
                    redactedData = startBlock.path("data").asText("");
                }
                case "tool_use" -> {
                    this.id = startBlock.path("id").asText(null);
                    this.name = startBlock.path("name").asText(null);
                    // R515(审查发现,曾静默失效):start 帧里的 input 是**空对象占位符**,
                    // 官方文档明确 "the initial content_block_start event contains
                    // input: {} ... This is a placeholder",累积约定是
                    // "initialize an empty string",只追加 input_json_delta 的 partial_json。
                    //
                    // 此前这里把 start 的 input 也拼进缓冲区,于是累积结果变成
                    // `{}{"path":"a.txt"}`。Jackson 的 readTree 对此**不报错** ——
                    // 它解析出首个 `{}` 后就停止,静默忽略尾随内容(实测确认)。
                    // 后果:Anthropic 流式返回的每一个 tool_use 都拿到空入参,
                    // 工具因缺参报错或行为异常,而流解析层毫无察觉、也不会抛异常。
                    // 该路径此前 0 覆盖(input_json_delta 在全仓测试中一次都没出现),
                    // 所以这个 bug 一直没被发现。
                    //
                    // 现在:空对象不当初始值;只有**非空**对象才视为"入参已随 start 给出",
                    // 以兼容自行实现的服务端真的在 start 帧带完整入参的情形。
                    JsonNode initialInput = startBlock.path("input");
                    if (initialInput.isObject() && !initialInput.isEmpty()) {
                        inputJson.append(initialInput.toString());
                        inputStarted = true;
                    }
                }
                default -> {
                    this.id = null;
                    this.name = null;
                }
            }
        }

        void applyDelta(JsonNode delta, ChatProvider.Listener listener) {
            switch (delta.path("type").asText()) {
                case "text_delta" -> {
                    String part = delta.path("text").asText("");
                    text.append(part);
                    if (listener != null) {
                        listener.onTextDelta(part);
                    }
                }
                case "thinking_delta" -> thinking.append(delta.path("thinking").asText(""));
                // R543(P0-1)：每个 thinking 块末尾必发 signature_delta，以前落在 default 被丢
                case "signature_delta" -> signature.append(delta.path("signature").asText(""));
                // 工具入参被切成任意位置的 JSON 碎片(可能把一个字符串字面量劈成两半),
                // 只有全部拼完才是合法 JSON,所以这里只累积、不解析。
                case "input_json_delta" -> {
                    inputJson.append(delta.path("partial_json").asText(""));
                    inputStarted = true;
                }
                default -> {
                    // 忽略未知增量
                }
            }
        }

        /**
         * 把累积的内容定稿为中立内容块(流读完后调用一次)。
         *
         * <p>工具入参在此才解析:拼好的 JSON 若仍解析失败,不抛异常中断整轮,
         * 而是产出带 {@code _parse_error} 的入参对象 —— 工具会因为参数不对返回错误,
         * 模型从而有机会自行修正,好过整个 turn 崩掉。
         *
         * @return 内容块;未知块类型返回 null(调用方跳过)
         */
        ContentBlock toBlock() {
            return switch (type) {
                case "text" -> new ContentBlock.Text(text.toString());
                case "thinking" -> new ContentBlock.Thinking(thinking.toString(),
                        signature.isEmpty() ? null : signature.toString());
                case "redacted_thinking" -> new ContentBlock.Redacted(redactedData == null ? "" : redactedData);
                case "tool_use" -> {
                    JsonNode input = NODES.objectNode();
                    if (inputStarted) {
                        try {
                            JsonNode parsed = MAPPER.readTree(inputJson.toString());
                            if (parsed != null) {
                                input = parsed;
                            }
                        } catch (IOException e) {
                            input = NODES.objectNode().put("_parse_error", inputJson.toString());
                        }
                    }
                    yield ContentBlock.ToolUse.withInput(id, name, input);
                }
                default -> null;
            };
        }
    }

    // 第 8 批:原 private static readLimited 已删除。错误响应体的有界读取统一走
    // BoundedReads.readDiagnostic(静默截断 + 失败转诊断文本),与 OpenAICompatProvider
    // 共用同一份字节级实现,不再各自复制 readNBytes 循环。
}
