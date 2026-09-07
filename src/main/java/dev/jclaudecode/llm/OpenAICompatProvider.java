package dev.jclaudecode.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import dev.jclaudecode.model.Role;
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
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30)).build();
    }

    public static OpenAICompatProvider create(String apiKey, String baseUrl, String model) {
        return new OpenAICompatProvider(apiKey, baseUrl, model);
    }

    public static OpenAICompatProvider fromEnv() {
        return fromEnv(null);
    }

    /** 从环境变量构建,modelOverride 非空时覆盖 OPENAI_MODEL(--model 旗标,notes/14 D1)。 */
    public static OpenAICompatProvider fromEnv(String modelOverride) {
        String key = System.getenv("OPENAI_API_KEY");
        if (key == null || key.isBlank()) {
            throw new IllegalStateException(
                    "OPENAI_API_KEY 未设置(或打算接本地 Ollama 时请设 OPENAI_BASE_URL + 任意 key)。");
        }
        String model = (modelOverride == null || modelOverride.isBlank())
                ? System.getenv("OPENAI_MODEL")
                : modelOverride;
        return new OpenAICompatProvider(key, System.getenv("OPENAI_BASE_URL"), model);
    }

    @Override
    public ProviderInfo info() {
        return new ProviderInfo("openai-compatible", "OpenAI 兼容 (" + model + ") @ " + baseUrl, model);
    }

    @Override
    public AssistantTurn stream(TurnRequest request, ChatProvider.Listener listener)
            throws IOException, InterruptedException {

        ObjectNode body = NODES.objectNode();
        body.put("model", model);
        body.put("max_tokens", request.maxTokens());
        body.put("stream", true);
        // Jackson 2.16+ 弃用 ObjectNode#put(String, JsonNode),语义等价替代为 set(...)
        body.set("messages", toApiMessages(request.system(), request.messages()));
        ArrayNode tools = toApiTools(request.tools());
        if (tools.size() > 0) {
            body.set("tools", tools);
        }

        HttpRequest httpRequest = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl.replaceAll("/+$", "") + "/chat/completions"))
                .timeout(Duration.ofMinutes(10))
                .header("content-type", "application/json")
                .header("authorization", "Bearer " + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();

        HttpResponse<InputStream> response = http.send(httpRequest, HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() >= 300) {
            String errorBody = readLimited(response.body(), 800);
            throw new IOException("OpenAI 兼容 API 错误 " + response.statusCode() + ": " + errorBody);
        }

        try (InputStream in = response.body();
             BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            return consumeSse(reader, listener);
        }
    }

    /**
     * 把中立消息转成 OpenAI chat messages:
     * - system 单独一条;user 文本一条;tool_result 拆成 role:"tool" 消息(紧随其 assistant);
     * - assistant 的 tool_use 合进 tool_calls;thinking 丢弃(chat completions 无此概念)。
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
                for (ContentBlock block : message.content()) {
                    if (block instanceof ContentBlock.Text t) {
                        textBlocks.add(t);
                    } else if (block instanceof ContentBlock.ToolResult result) {
                        ObjectNode toolMsg = NODES.objectNode();
                        toolMsg.put("role", "tool");
                        toolMsg.put("tool_call_id", result.toolUseId());
                        toolMsg.put("content", result.content());
                        array.add(toolMsg);
                    }
                }
                if (!textBlocks.isEmpty()) {
                    StringBuilder text = new StringBuilder();
                    for (ContentBlock block : textBlocks) {
                        text.append(((ContentBlock.Text) block).text());
                    }
                    ObjectNode userMsg = NODES.objectNode();
                    userMsg.put("role", "user");
                    userMsg.put("content", text.toString());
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

    /** 消费 chat completions SSE:累积 content 与按 index 累积 tool_calls arguments。 */
    private AssistantTurn consumeSse(BufferedReader reader, ChatProvider.Listener listener) throws IOException {
        StringBuilder content = new StringBuilder();
        Map<Integer, ToolCallAcc> toolCalls = new LinkedHashMap<>();
        String finishReason = null;

        String line;
        while ((line = reader.readLine()) != null) {
            if (!line.startsWith("data:")) {
                continue;
            }
            String data = line.substring("data:".length()).trim();
            if (data.isEmpty()) {
                continue;
            }
            if ("[DONE]".equals(data)) {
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
            JsonNode calls = delta.path("tool_calls");
            if (calls.isArray()) {
                for (JsonNode call : calls) {
                    int index = call.path("index").asInt(0);
                    ToolCallAcc acc = toolCalls.computeIfAbsent(index, i -> new ToolCallAcc());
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

        String stopReason = switch (finishReason == null ? "" : finishReason) {
            case "tool_calls" -> "tool_use";
            case "stop" -> "end_turn";
            case "length" -> "max_tokens";
            case "content_filter" -> "content_filter";
            default -> finishReason;
        };
        AssistantTurn turn = new AssistantTurn(blocks, stopReason);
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

    private static String readLimited(InputStream in, int max) {
        try {
            byte[] bytes = in.readNBytes(max);
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "(读取响应体失败: " + e.getMessage() + ")";
        }
    }
}
