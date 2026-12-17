package dev.jclaudecode.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import dev.jclaudecode.model.Role;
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
 * OpenAI 兼容 Chat Completions 适配器(ADR-002 的 ChatProvider 实现,FR-40)。
 * 可接 OpenAI / DeepSeek / 本地 Ollama 等 OpenAI 兼容端点。
 *
 * 协议要点(学习记录见会话内 notes/06 预留):
 * - 工具定义:tools:[{type:"function",function:{name,description,parameters(JSON Schema)}}]
 * - assistant 侧 tool 调用:tool_calls:[{id,type:"function",function:{name,arguments:"JSON 字符串"}}]
 * - 工具结果以独立消息回填:{role:"tool",tool_call_id,content}
 * - 流式:每行 data: {chunk},chunk.choices[0].delta 携带 content 片段或
 *   tool_calls:[{index,id?,function:{name?,arguments?片段}}];结束行 data: [DONE]
 * - finish_reason:"tool_calls" → 停因 tool_use;"stop" → end_turn
 *
 * <p><b>与 Anthropic 的形态差异(都收敛到中立模型)</b>:
 * <ul>
 *   <li>system 不是独立字段而是首条 {@code role:"system"} 消息;</li>
 *   <li>工具结果不是 content 块,而是独立的 {@code role:"tool"} 消息,靠 {@code tool_call_id} 关联;</li>
 *   <li>{@code thinking} 块在协议里没有对应物,只能丢弃;</li>
 *   <li>assistant 侧无文本时 content 必须显式为 null,不能给空串(部分兼容实现会报错)。</li>
 * </ul>
 *
 * <p>流的收尾依赖 {@code data: [DONE]} 行(Anthropic 用 message_stop)。工具入参同样需要
 * 按 index 把 {@code arguments} 碎片累积后整体解析(见 {@code ToolCallAcc})。
 * 与 Anthropic 一致,本类<b>没有</b>接 {@link WithRetry}:HTTP 失败直接以 IOException 抛出。
 */
public final class OpenAICompatProvider implements ChatProvider {

    public static final String DEFAULT_MODEL = "gpt-4o-mini";
    public static final String DEFAULT_BASE_URL = "https://api.openai.com/v1";

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

    private final String apiKey;
    private final String baseUrl;
    private final String model;
    private final HttpClient http;

    private OpenAICompatProvider(String apiKey, String baseUrl, String model) {
        this.apiKey = apiKey;
        this.baseUrl = (baseUrl == null || baseUrl.isBlank()) ? DEFAULT_BASE_URL : baseUrl;
        this.model = (model == null || model.isBlank()) ? DEFAULT_MODEL : model;
        // 代理(notes/334):同 AnthropicProvider,未配置时回落 JVM 默认选择器
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(dev.jclaudecode.net.Timeouts.connectMillis()))
                .proxy(dev.jclaudecode.net.ProxySettings.fromEnv()).build();
    }

    /**
     * 测试接缝(notes/33 D2):包私有构造器,HttpClient 可注入。
     * 生产路径仍走 {@link #create}/{@link #fromEnv}(默认客户端);
     * 同包测试可用本地 HttpServer 全链路验证。
     *
     * @param apiKey  API key
     * @param baseUrl 兼容端点根地址;null 或空白时回退 {@link #DEFAULT_BASE_URL}
     * @param model   模型名;null 或空白时回退 {@link #DEFAULT_MODEL}
     * @param client  注入的 HttpClient(超时/连接可配)
     */
    OpenAICompatProvider(String apiKey, String baseUrl, String model, HttpClient client) {
        this.apiKey = apiKey;
        this.baseUrl = (baseUrl == null || baseUrl.isBlank()) ? DEFAULT_BASE_URL : baseUrl;
        this.model = (model == null || model.isBlank()) ? DEFAULT_MODEL : model;
        this.http = client;
    }

    /**
     * 直接用工房参数创建实例。
     *
     * @param apiKey  API key;接本地 Ollama 等无需鉴权的端点时,填任意非空串即可
     * @param baseUrl 兼容端点根地址(如 {@code https://api.openai.com/v1}、{@code http://localhost:11434/v1});
     *                null 或空白时回退 {@link #DEFAULT_BASE_URL}
     * @param model   模型名;null 或空白时回退 {@link #DEFAULT_MODEL}
     * @return 新的 Provider 实例
     */
    public static OpenAICompatProvider create(String apiKey, String baseUrl, String model) {
        return new OpenAICompatProvider(apiKey, baseUrl, model);
    }

    /**
     * 从环境变量构建(等价于 {@code fromEnv(null)}):读 OPENAI_API_KEY / OPENAI_BASE_URL / OPENAI_MODEL。
     *
     * @return 新的 Provider 实例
     * @throws IllegalStateException OPENAI_API_KEY 未设置
     */
    public static OpenAICompatProvider fromEnv() {
        return fromEnv(null);
    }

    /**
     * 从环境变量构建,modelOverride 非空时覆盖 OPENAI_MODEL(--model 旗标,notes/14 D1)。
     *
     * @param modelOverride CLI {@code --model} 指定的模型名;null 或空白表示不覆盖
     * @return 新的 Provider 实例
     * @throws IllegalStateException OPENAI_API_KEY 未设置
     */
    public static OpenAICompatProvider fromEnv(String modelOverride) {
        return fromEnvValues(System.getenv("OPENAI_API_KEY"), System.getenv("OPENAI_BASE_URL"),
                System.getenv("OPENAI_MODEL"), modelOverride);
    }

    /**
     * 环境变量装配纯函数(包内可测):缺 key 抛可读错误;modelOverride 非空覆盖 env 的模型。
     *
     * @param key           OPENAI_API_KEY 值
     * @param baseUrl       OPENAI_BASE_URL 值(空白时由构造器回退默认)
     * @param model         OPENAI_MODEL 值
     * @param modelOverride CLI --model 覆盖值;null/空白不覆盖
     * @return 新的 Provider 实例
     */
    static OpenAICompatProvider fromEnvValues(String key, String baseUrl, String model,
                                              String modelOverride) {
        if (key == null || key.isBlank()) {
            throw new IllegalStateException(
                    "OPENAI_API_KEY 未设置(或打算接本地 Ollama 时请设 OPENAI_BASE_URL + 任意 key)。");
        }
        String effectiveModel = (modelOverride == null || modelOverride.isBlank())
                ? model : modelOverride;
        return new OpenAICompatProvider(key, baseUrl, effectiveModel);
    }

    /**
     * 供应商标识:{@code id} 固定为 {@code openai-compatible},展示名含模型与端点,
     * 便于用户确认自己连的是官方端点还是本地 Ollama。
     *
     * @return 本实例的标识信息
     */
    @Override
    public ProviderInfo info() {
        return new ProviderInfo("openai-compatible", "OpenAI 兼容 (" + model + ") @ " + baseUrl, model);
    }

    /**
     * 发起一次流式 chat completions 调用,读到 {@code data: [DONE]} 或流末后返回完整结果。
     *
     * @param request  system(会转成首条 system 消息)+ 消息历史 + 工具定义 + 输出上限
     * @param listener 文本增量回调(可为 null);流读完时还会收到一次 onTurnFinished
     * @return 本轮内容块与停因;停因为 {@code tool_use}(由 finish_reason "tool_calls" 映射而来)
     *         表示模型在等工具结果
     * @throws IOException          非 2xx 响应(消息里含状态码与截断后的响应体)、网络或读流错误
     * @throws InterruptedException 请求或读流期间线程被中断
     */
    @Override
    public AssistantTurn stream(TurnRequest request, ChatProvider.Listener listener)
            throws IOException, InterruptedException {

        ObjectNode body = NODES.objectNode();
        body.put("model", model);
        // 方言适配(notes/336):o 系列/gpt-5 不认 max_tokens,必须写 max_completion_tokens,
        // 否则直接 400 —— 表现是"换新模型就用不了"
        ModelDialect.applyTokenLimit(body, model, request.maxTokens());
        body.put("stream", true);
        // Jackson 2.16+ 弃用 ObjectNode#put(String, JsonNode),语义等价替代为 set(...)
        body.set("messages", toApiMessages(request.system(), request.messages()));
        ArrayNode tools = toApiTools(request.tools());
        if (tools.size() > 0) {
            body.set("tools", tools);
        }
        // 用量上报(notes/337):OpenAI 要求流式显式打开 include_usage 才会回 usage 帧。
        // 这是个"多发的参数",严格网关可能因未知字段直接 400,故默认只在官方端点开启,
        // 自建网关需显式 JCC_OPENAI_INCLUDE_USAGE=1(=0 可强制关闭)。
        if (includeUsage()) {
            body.putObject("stream_options").put("include_usage", true);
        }

        HttpRequest httpRequest = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl.replaceAll("/+$", "") + "/chat/completions"))
                // 等响应头超时(notes/335):沿用既有 10 分钟默认,但改为可配
                .timeout(Duration.ofMillis(dev.jclaudecode.net.Timeouts.responseMillis()))
                .header("content-type", "application/json")
                .header("authorization", "Bearer " + apiKey)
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
            // 第 12 批(OPEN-ITEMS §2.21):与 Anthropic 侧同口径 —— 错误响应体读取也套
            // 「空闲看门狗 + 取消轮询」,防止服务端发完错误响应头后卡住导致无限阻塞。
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
            String truncated = errorBody.length() > 500 ? dev.jclaudecode.tool.TruncateService.safeCut(errorBody, 500) + "…" : errorBody;
            throw new HttpStatusException(response.statusCode(), hdrs, truncated);
        }
        // R491(审查 §2.13):与 Anthropic 侧同口径的 SSE 形态校验
        // R517(整体审查):guard 抛异常时先关响应流再抛,否则每次尝试泄漏一条连接
        try {
            EventStreamGuard.requireEventStream(response);
        } catch (StreamIncompleteException e) {
            try {
                response.body().close(); // 仅关闭;不消费(拦截页内容无价值)
            } catch (IOException ignored) {
                // 关不上:连接最终由 HttpClient 空闲回收
            }
            throw e;
        }

        // 流内空闲看门狗(notes/335):与 AnthropicProvider 同口径;
        // 第 11 批(OPEN-ITEMS §1.2):同一看门狗同时轮询取消,覆盖首字节未到(b)与帧间空隙(c)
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

    /**
     * 把中立消息转成 OpenAI chat messages:
     * - system 单独一条;user 文本一条;tool_result 拆成 role:"tool" 消息(紧随其 assistant);
     * - assistant 的 tool_use 合进 tool_calls;thinking 丢弃(chat completions 无此概念)。
     *
     * <p>同一条 USER 消息里若既有 tool_result 又有文本,会先产出 role:"tool" 消息、
     * 再把文本合并成一条 role:"user" 消息 —— 因为该协议下工具结果必须是独立消息,
     * 无法与用户文本混在一条里。
     *
     * @param system   系统提示词;为空时不生成 system 消息
     * @param messages 中立消息历史
     * @return OpenAI chat messages 数组
     */
    private static ArrayNode toApiMessages(String system, List<Message> messages) {
        ArrayNode array = NODES.arrayNode();
        if (system != null && !system.isBlank()) {
            ObjectNode sys = NODES.objectNode();
            sys.put("role", "system");
            sys.put("content", system);
            array.add(sys);
        }
        for (Message message : messages) {
            if (message.role() == Role.USER) {
                List<ContentBlock> textBlocks = new ArrayList<>();
                List<ContentBlock.Image> images = new ArrayList<>();
                for (ContentBlock block : message.content()) {
                    if (block instanceof ContentBlock.Text t) {
                        textBlocks.add(t);
                    } else if (block instanceof ContentBlock.Image img) {
                        images.add(img);
                    } else if (block instanceof ContentBlock.ToolResult result) {
                        ObjectNode toolMsg = NODES.objectNode();
                        toolMsg.put("role", "tool");
                        toolMsg.put("tool_call_id", result.toolUseId());
                        toolMsg.put("content", result.content());
                        array.add(toolMsg);
                    }
                }
                if (!textBlocks.isEmpty() || !images.isEmpty()) {
                    StringBuilder text = new StringBuilder();
                    for (ContentBlock block : textBlocks) {
                        text.append(((ContentBlock.Text) block).text());
                    }
                    ObjectNode userMsg = NODES.objectNode();
                    userMsg.put("role", "user");
                    if (images.isEmpty()) {
                        // 纯文本:保持历史形态(单字符串),既有请求体逐字不变
                        userMsg.put("content", text.toString());
                    } else {
                        // 带图:content 必须走 parts 数组——OpenAI 的 image_url 只允许出现在
                        // user 消息里,且与文本混排时必须用数组形态(notes/385)
                        ArrayNode parts = NODES.arrayNode();
                        if (text.length() > 0) {
                            ObjectNode textPart = parts.addObject();
                            textPart.put("type", "text");
                            textPart.put("text", text.toString());
                        }
                        for (ContentBlock.Image img : images) {
                            ObjectNode part = parts.addObject();
                            part.put("type", "image_url");
                            part.putObject("image_url").put("url",
                                    "data:" + img.mediaType() + ";base64," + img.base64Data());
                        }
                        userMsg.set("content", parts);
                    }
                    array.add(userMsg);
                }
            } else { // assistant
                StringBuilder text = new StringBuilder();
                ArrayNode toolCalls = null;
                for (ContentBlock block : message.content()) {
                    if (block instanceof ContentBlock.Text t) {
                        text.append(t.text());
                    } else if (block instanceof ContentBlock.ToolUse toolUse) {
                        if (toolCalls == null) {
                            toolCalls = NODES.arrayNode();
                        }
                        ObjectNode call = toolCalls.addObject();
                        call.put("id", toolUse.id());
                        call.put("type", "function");
                        ObjectNode fn = call.putObject("function");
                        fn.put("name", toolUse.name());
                        fn.put("arguments", toolUse.input().toString());
                    }
                }
                ObjectNode assistantMsg = NODES.objectNode();
                assistantMsg.put("role", "assistant");
                assistantMsg.put("content", text.length() == 0 ? null : text.toString());
                if (toolCalls != null && toolCalls.size() > 0) {
                    assistantMsg.set("tool_calls", toolCalls);
                }
                array.add(assistantMsg);
            }
        }
        return array;
    }

    private static ArrayNode toApiTools(List<ToolSpec> specs) {
        ArrayNode array = NODES.arrayNode();
        if (specs == null) {
            return array;
        }
        for (ToolSpec spec : specs) {
            ObjectNode tool = array.addObject();
            tool.put("type", "function");
            ObjectNode fn = tool.putObject("function");
            fn.put("name", spec.name());
            if (spec.description() != null && !spec.description().isBlank()) {
                fn.put("description", spec.description());
            }
            fn.set("parameters", spec.parameters());
        }
        return array;
    }

    /**
     * 是否请求 usage 帧(notes/337):官方端点默认开,自建网关需显式开启。
     *
     * @return true = 在请求体里带 {@code stream_options.include_usage}
     */
    boolean includeUsage() {
        return includeUsageFor(System.getenv("JCC_OPENAI_INCLUDE_USAGE"), baseUrl);
    }

    /**
     * usage 请求判定纯函数(包内可测):env 非空优先且 strip 后仅 "0"/"false" 关闭;
     * 否则仅官方端点默认开启。
     *
     * @param env     JCC_OPENAI_INCLUDE_USAGE 值
     * @param baseUrl 解析后的 baseUrl
     * @return true = 在请求体里带 {@code stream_options.include_usage}
     */
    static boolean includeUsageFor(String env, String baseUrl) {
        if (env != null && !env.isBlank()) {
            return !"0".equals(env.strip()) && !"false".equalsIgnoreCase(env.strip());
        }
        return baseUrl != null && baseUrl.contains("api.openai.com");
    }

    /**
     * 消费 chat completions SSE:累积 content 与按 index 累积 tool_calls arguments。
     *
     * @param reader   SSE 流
     * @param listener 文本增量回调(可为 null)
     * @return 本轮内容块(文本在前、工具调用按 index 序在后)与归一化后的停因
     * @throws IOException 底层读流失败(单个坏 JSON 帧会被跳过而非抛出)
     */
    private AssistantTurn consumeSse(BufferedReader reader, ChatProvider.Listener listener) throws IOException {
        StringBuilder content = new StringBuilder();
        Map<Integer, ToolCallAcc> toolCalls = new LinkedHashMap<>();
        // 索引缺省兜底用:最后触达的累加器(无 id 的碎片追加到它)
        int lastToolCallIndex = 0;
        String finishReason = null;
        // 用量(notes/337):usage 帧的 choices 为空数组,必须在取 choices[0] 之前先读
        int usageInput = -1;
        int usageOutput = -1;
        // SSE error 帧信息(round 400):局部变量,理由同 Anthropic 侧——做成实例字段会跨
        // stream() 调用残留,让下一轮正常但为空的响应被误判为错误。
        String sseErrorType = null;
        String sseErrorMessage = null;
        // R491(审查 §2.13):[DONE] 是否到达(对应 Anthropic 的 message_stop)
        boolean sawDone = false;

        String line;
        while ((line = reader.readLine()) != null) {
            // R456(G84):协作式取消,口径与 AnthropicProvider 一致
            if (listener != null && listener.isCancelled()) {
                throw new java.util.concurrent.CancellationException("用户取消了本轮");
            }
            if (!line.startsWith("data:")) {
                continue;
            }
            String data = line.substring("data:".length()).trim();
            if (data.isEmpty()) {
                continue;
            }
            // [DONE] 是 chat completions 约定的流终止哨兵。必须主动 break 而不是继续读:
            // 部分兼容实现会在 [DONE] 之后继续发送 usage 帧或保持连接,继续读既无意义也可能阻塞。
            if ("[DONE]".equals(data)) {
                sawDone = true; // R491:流完成度标记
                break;
            }
            JsonNode chunk;
            try {
                chunk = MAPPER.readTree(data);
            } catch (IOException e) {
                continue; // 坏帧跳过
            }
            if (chunk == null) {
                continue;
            }
            JsonNode chunkUsage = chunk.path("usage");
            if (chunkUsage.isObject()) {
                if (chunkUsage.has("prompt_tokens")) {
                    usageInput = chunkUsage.path("prompt_tokens").asInt(usageInput);
                }
                if (chunkUsage.has("completion_tokens")) {
                    usageOutput = chunkUsage.path("completion_tokens").asInt(usageOutput);
                }
            }
            // SSE error 帧(round 400,与 Anthropic 侧同口径):兼容网关在流中途失败时
            // 会推一个 {"error":{...}} 帧而不是改 HTTP 状态码(此时响应头早已是 200)。
            // 此前完全不认这个帧,坏帧被当成"没有 choices 的普通帧"跳过 → 流自然结束后
            // 得到一个空 turn,模型侧表现为"莫名其妙回了空内容",重试意图也无从谈起。
            // 记录后由下方后置检查抛出结构化异常,让 WithRetry 按错误类型决定是否退避。
            JsonNode errNode = chunk.path("error");
            if (errNode.isObject() && errNode.size() > 0) {
                String errType = errNode.path("type").asText(
                        errNode.path("code").asText("api_error"));
                sseErrorType = errType;
                sseErrorMessage = errNode.path("message").asText("");
            }
            JsonNode choice = chunk.path("choices").path(0);
            if (choice.isMissingNode()) {
                continue;
            }
            String reason = choice.path("finish_reason").asText();
            if (reason != null && !reason.isEmpty() && !"null".equals(reason)) {
                finishReason = reason;
            }
            JsonNode delta = choice.path("delta");
            if (delta.isMissingNode()) {
                continue;
            }
            String textDelta = delta.path("content").asText("");
            if (!textDelta.isEmpty()) {
                content.append(textDelta);
                if (listener != null) {
                    listener.onTextDelta(textDelta);
                }
            }
            // 工具入参(arguments)是任意切分的 JSON 碎片,且 id/name 只在首个分片出现 ——
            // 因此按 index 归集到一个累加器,后续分片只补 arguments,最后整体解析一次。
            //
            // index 缺省的兜底(挂账 4/R523):部分兼容网关在一帧里发完整 tool_calls 却不带
            // index(整个数组套在 SSE 里发一次),旧代码 asInt(0) 会把所有调用并进 0 号
            // 累加器 —— id/name 取首调用的,arguments 直接拼接,readTree 静默只解析首段,
            // 其余调用凭空消失(与 e305787 同构的静默吞参数)。判据:带 id = 新调用边界
            // (同 id 重复帧归同一累加器);无 id = 当前调用的后续碎片,追加到最后触达的累加器。
            JsonNode calls = delta.path("tool_calls");
            if (calls.isArray()) {
                for (JsonNode call : calls) {
                    ToolCallAcc acc;
                    if (call.hasNonNull("index")) {
                        int index = call.path("index").asInt();
                        acc = toolCalls.computeIfAbsent(index, i -> new ToolCallAcc());
                        lastToolCallIndex = index;
                    } else if (!call.path("id").asText("").isEmpty()) {
                        String callId = call.path("id").asText();
                        ToolCallAcc existing = findToolCallById(toolCalls, callId);
                        if (existing != null) {
                            acc = existing;
                        } else {
                            int index = nextSyntheticToolCallIndex(toolCalls);
                            acc = new ToolCallAcc();
                            toolCalls.put(index, acc);
                            lastToolCallIndex = index;
                        }
                    } else {
                        acc = toolCalls.computeIfAbsent(lastToolCallIndex, i -> new ToolCallAcc());
                    }
                    if (acc.id == null) {
                        String id = call.path("id").asText(null);
                        if (id != null && !id.isEmpty()) {
                            acc.id = id;
                        }
                    }
                    JsonNode fn = call.path("function");
                    if (acc.name == null) {
                        String name = fn.path("name").asText(null);
                        if (name != null && !name.isEmpty()) {
                            acc.name = name;
                        }
                    }
                    String argsFragment = fn.path("arguments").asText("");
                    if (!argsFragment.isEmpty()) {
                        acc.arguments.append(argsFragment);
                    }
                }
            }
        }

        // 组装中立内容块:文本在前,工具调用按 index 序在后
        List<ContentBlock> blocks = new ArrayList<>();
        if (content.length() > 0) {
            blocks.add(new ContentBlock.Text(content.toString()));
        }
        if (!toolCalls.isEmpty()) {
            List<Integer> indexes = new ArrayList<>(toolCalls.keySet());
            indexes.sort(Comparator.naturalOrder());
            for (int index : indexes) {
                ToolCallAcc acc = toolCalls.get(index);
                JsonNode input = NODES.objectNode();
                if (acc.arguments.length() > 0) {
                    try {
                        JsonNode parsed = MAPPER.readTree(acc.arguments.toString());
                        if (parsed != null) {
                            input = parsed;
                        }
                    } catch (IOException e) {
                        input = NODES.objectNode().put("_parse_error", acc.arguments.toString());
                    }
                }
                String id = acc.id == null ? "call_" + index : acc.id;
                blocks.add(ContentBlock.ToolUse.withInput(id, acc.name, input));
            }
        }

        // 把各家 finish_reason 归一成 Anthropic 的停因,让 AgentLoop 只需认一套字符串;
        // 未知取值原样透传(default 分支),便于排查新出现的停因而不会静默变成 end_turn。
        String stopReason = switch (finishReason == null ? "" : finishReason) {
            case "tool_calls" -> "tool_use";
            case "stop" -> "end_turn";
            case "length" -> "max_tokens";
            case "content_filter" -> "content_filter";
            default -> finishReason;
        };
        // SSE error 帧后置检查(round 400,与 Anthropic 侧同构):流里报过错且没产出任何
        // 有效内容时抛结构化异常,让 WithRetry 按错误类型决定是否退避重试。
        if (sseErrorType != null && !sseErrorType.isEmpty() && blocks.isEmpty()) {
            throw new SseStreamException(sseErrorType, sseErrorMessage);
        }
        // R491(审查 §2.13):口径与 Anthropic 侧一致 —— 无终止哨兵 + 无内容 + 无停因 = 流截断。
        // 注意 stopReason 在缺少 finish_reason 时就是 null,故此处判断同样成立。
        if (!sawDone && blocks.isEmpty() && sseErrorType == null && stopReason == null) {
            throw new StreamIncompleteException(
                    "未收到 [DONE],且本轮没有内容也没有停因 —— "
                            + "连接可能在响应中途断开,或网关返回了非 SSE 响应。");
        }
        AssistantTurn turn = new AssistantTurn(blocks, stopReason, new Usage(usageInput, usageOutput));
        if (listener != null) {
            listener.onTurnFinished(turn);
        }
        return turn;
    }

    private static final class ToolCallAcc {
        private String id;
        private String name;
        private final StringBuilder arguments = new StringBuilder();
    }

    /**
     * 按 id 找已有累加器(挂账 4)。
     *
     * <p>网关重复在每帧带同 id 时,后续帧虽无 index 也归回同一调用,不得另起累加器
     * ——否则一个调用会被拆成多个 tool_use,与 tool_result 配对张冠李戴。
     */
    private static ToolCallAcc findToolCallById(Map<Integer, ToolCallAcc> toolCalls, String id) {
        for (ToolCallAcc acc : toolCalls.values()) {
            if (id.equals(acc.id)) {
                return acc;
            }
        }
        return null;
    }

    /**
     * 为无 index 的调用分配合成索引(挂账 4)。
     *
     * <p>基线取 1000000:排进真实 index 之后,同时保证同一流内多个合成调用之间
     * 按<b>到达顺序</b>递增(集合按 index 自然序产出,排序即到达序)。真实网关的
     * index 不会接近该量级,碰撞仅存于理论。
     */
    private static int nextSyntheticToolCallIndex(Map<Integer, ToolCallAcc> toolCalls) {
        int index = 1_000_000;
        while (toolCalls.containsKey(index)) {
            index++;
        }
        return index;
    }

    // 第 8 批:原 private static readLimited 已删除,改走 BoundedReads.readDiagnostic。
    // 语义逐字保留:读前 800 字节、静默截断、读取失败转诊断文本、流由调用方 try-with-resources 关。
}
