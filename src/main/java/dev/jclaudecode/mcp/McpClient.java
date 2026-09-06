package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * MCP 客户端(notes/15 §2/§6):握手(initialize → initialized 通知 → tools/list),
 * 调用工具(tools/call),失败给可读错误不崩。协议版本 2025-03-26。
 */
public final class McpClient implements AutoCloseable {

    public static final String PROTOCOL_VERSION = "2025-03-26";

    /** 服务端暴露的一个工具(名称/描述/参数 JSON Schema)。 */
    public record ToolSpec(String name, String description, JsonNode inputSchema) {
    }

    private final JsonRpcClient rpc;
    private final String serverName;
    private final List<ToolSpec> tools;

    private McpClient(JsonRpcClient rpc, String serverName, List<ToolSpec> tools) {
        this.rpc = rpc;
        this.serverName = serverName;
        this.tools = tools;
    }

    /** 连接并握手;失败抛 IOException(上层警告跳过,不崩)。 */
    public static McpClient connect(Transport transport, String serverName) throws IOException {
        JsonRpcClient rpc = new JsonRpcClient(transport);
        ObjectNode params = JsonNodeFactory.instance.objectNode();
        params.put("protocolVersion", PROTOCOL_VERSION);
        ObjectNode capabilities = params.putObject("capabilities");
        capabilities.putObject("tools");
        ObjectNode clientInfo = params.putObject("clientInfo");
        clientInfo.put("name", "jcc");
        clientInfo.put("version", "0.3");
        JsonNode initResult = rpc.call("initialize", params);
        // 版本协商:以服务端应答为准(允许降级;我们用到的原语跨版本稳定)
        String negotiated = initResult.path("protocolVersion").asText(PROTOCOL_VERSION);
        rpc.notify("notifications/initialized", null);

        List<ToolSpec> tools = new ArrayList<>();
        JsonNode listResult = rpc.call("tools/list", null);
        for (JsonNode tool : listResult.path("tools")) {
            tools.add(new ToolSpec(
                    tool.path("name").asText(),
                    tool.path("description").asText(""),
                    tool.path("inputSchema")));
        }
        return new McpClient(rpc, serverName, tools);
    }

    public String serverName() {
        return serverName;
    }

    /** 服务端暴露的工具列表(不可变)。 */
    public List<ToolSpec> tools() {
        return Collections.unmodifiableList(tools);
    }

    /** 调用工具;isError=true 视为失败并抛可读异常。 */
    public String callTool(String name, JsonNode arguments) throws IOException {
        ObjectNode params = JsonNodeFactory.instance.objectNode();
        params.put("name", name);
        if (arguments != null && arguments.isObject()) {
            params.set("arguments", arguments);
        }
        JsonNode result = rpc.call("tools/call", params);
        if (result.path("isError").asBoolean(false)) {
            throw new McpProtocolException("MCP 工具执行失败: " + flattenText(result));
        }
        return flattenText(result);
    }

    /** 展平 result.content 里的 text 块(仅 text 类型;其余忽略,v0.3 范围)。 */
    static String flattenText(JsonNode result) {
        StringBuilder sb = new StringBuilder();
        JsonNode content = result.path("content");
        if (content.isArray()) {
            for (JsonNode block : content) {
                if ("text".equals(block.path("type").asText())) {
                    if (!sb.isEmpty()) {
                        sb.append('\n');
                    }
                    sb.append(block.path("text").asText());
                }
            }
        }
        return sb.toString();
    }

    @Override
    public void close() throws IOException {
        rpc.close();
    }
}