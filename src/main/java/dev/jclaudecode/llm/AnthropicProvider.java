package dev.jclaudecode.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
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

    private AnthropicProvider(String apiKey, String model) {
        this.apiKey = apiKey;
        this.model = model == null || model.isBlank() ? DEFAULT_MODEL : model;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30)).build();
    }

    public static AnthropicProvider create(String apiKey, String model) {
        return new AnthropicProvider(apiKey, model);
    }

    /** 从环境变量构建;缺少 ANTHROPIC_API_KEY 时抛出可读错误。 */
    public static AnthropicProvider fromEnv() {
        return fromEnv(null);
    }

    /** 从环境变量构建,modelOverride 非空时覆盖 ANTHROPIC_MODEL(--model 旗标,notes/14 D1)。 */
    public static AnthropicProvider fromEnv(String modelOverride) {
        String key = System.getenv("ANTHROPIC_API_KEY");
        if (key == null || key.isBlank()) {
            throw new IllegalStateException("ANTHROPIC_API_KEY 未设置。export ANTHROPIC_API_KEY=sk-ant-... 后重试。");
        }
        String model = (modelOverride == null || modelOverride.isBlank())
                ? System.getenv("ANTHROPIC_MODEL")
                : modelOverride;
        return new AnthropicProvider(key, model);
    }

    @Override
    public ProviderInfo info() {
        return new ProviderInfo("anthropic", "Anthropic (" + model + ")", model);
    }

    @Override
    public AssistantTurn stream(TurnRequest request, ChatProvider.Listener listener)
            throws IOException, InterruptedException {

        ObjectNode body = NODES.objectNode();
        body.put("model", model);
        body.put("max_tokens", request.maxTokens());
        body.put("stream", true);
        if (request.system() != null && !request.system().isBlank()) {
            body.put("system", request.system());
        }
        // Jackson 2.16+ 弃用 ObjectNode#put(String, JsonNode),语义等价替代为 set(...)
        body.set("messages", toApiMessages(request.messages()));
        ArrayNode tools = toAnthropicTools(request.tools());
        if (tools.size() > 0) {
            body.set("tools", tools);
        }

        HttpRequest httpRequest = HttpRequest.newBuilder()
                .uri(URI.create(API_URL))
                .timeout(Duration.ofMinutes(10))
                .header("content-type", "application/json")
                .header("x-api-key", apiKey)
                .header("anthropic-version", API_VERSION)
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();

        HttpResponse<InputStream> response = http.send(httpRequest, HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() >= 300) {
            String errorBody = readLimited(response.body(), 800);
            throw new IOException("Anthropic API 错误 " + response.statusCode() + ": " + errorBody);
        }

        try (InputStream in = response.body();
             BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            return consumeSse(reader, listener);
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

    /** 逐行消费 SSE:仅依赖 data: 里的 JSON type 字段,不依赖 event: 行名。 */
    private AssistantTurn consumeSse(BufferedReader reader, ChatProvider.Listener listener) throws IOException {
        Map<Integer, BlockBuilder> builders = new LinkedHashMap<>();
        String stopReason = null;

        String line;
        while ((line = reader.readLine()) != null) {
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
                case "message_start", "message_stop", "ping", "error" -> {
                    // message_delta 之外的事件帧无需处理;error 帧由连接终止兜底
                }
                case "message_delta" -> stopReason = data.path("delta").path("stop_reason").asText(stopReason);
                case "content_block_start" -> {
                    int index = data.path("index").asInt();
                    JsonNode block = data.path("content_block");
                    builders.put(index, new BlockBuilder(block.path("type").asText(), block));
                }
                case "content_block_delta" -> {
                    int index = data.path("index").asInt();
                    BlockBuilder builder = builders.get(index);
                    if (builder != null) {
                        builder.applyDelta(data.path("delta"), listener);
                    }
                }
                case "content_block_stop" -> {
                    // 块在 message_stop 后按 index 统一产出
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
        AssistantTurn turn = new AssistantTurn(blocks, stopReason);
        if (listener != null) {
            listener.onTurnFinished(turn);
        }
        return turn;
    }

    /** 一个内容块的累积器:文本/思考直接拼字符串;tool_use 拼 input JSON 片段。 */
    private static final class BlockBuilder {
        private final String type;
        private final String id;
        private final String name;
        private final StringBuilder text = new StringBuilder();
        private final StringBuilder thinking = new StringBuilder();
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
                }
                case "tool_use" -> {
                    this.id = startBlock.path("id").asText(null);
                    this.name = startBlock.path("name").asText(null);
                    String initial = startBlock.path("input").isObject()
                            ? startBlock.path("input").toString()
                            : "";
                    if (!initial.isEmpty()) {
                        inputJson.append(initial);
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
                case "input_json_delta" -> {
                    inputJson.append(delta.path("partial_json").asText(""));
                    inputStarted = true;
                }
                default -> {
                    // 忽略未知增量
                }
            }
        }

        ContentBlock toBlock() {
            return switch (type) {
                case "text" -> new ContentBlock.Text(text.toString());
                case "thinking" -> new ContentBlock.Thinking(thinking.toString());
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

    private static String readLimited(InputStream in, int max) {
        try {
            byte[] bytes = in.readNBytes(max);
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "(读取响应体失败: " + e.getMessage() + ")";
        }
    }
}
