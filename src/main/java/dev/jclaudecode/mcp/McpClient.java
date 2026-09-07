package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * MCP 客户端(notes/15 §2/§6 + notes/21 §3):握手(initialize → initialized 通知 →
 * tools/list),调用工具(tools/call),消费 resources/prompts(FR-54,ADR-010)。
 * 失败给可读错误不崩。协议版本 2025-03-26。
 */
public final class McpClient implements AutoCloseable {

    public static final String PROTOCOL_VERSION = "2025-03-26";

    /** 服务端暴露的一个工具(名称/描述/参数 JSON Schema)。 */
    public record ToolSpec(String name, String description, JsonNode inputSchema) {
    }

    /** 服务端暴露的一个资源(uri/名称/描述/MIME)。 */
    public record ResourceSpec(String uri, String name, String description, String mimeType) {
    }

    /** 资源模板(参数化 URI,RFC6570)。 */
    public record ResourceTemplateSpec(String uriTemplate, String name, String description) {
    }

    /** 服务端暴露的一个提示词模板。 */
    public record PromptSpec(String name, String description) {
    }

    private final JsonRpcClient rpc;
    private final String serverName;
    private final List<ToolSpec> tools;
    private final List<ResourceSpec> resources;
    private final List<ResourceTemplateSpec> resourceTemplates;
    private final List<PromptSpec> prompts;
    private final boolean hasResources;
    private final boolean hasPrompts;

    private McpClient(JsonRpcClient rpc, String serverName, List<ToolSpec> tools,
                      List<ResourceSpec> resources, List<ResourceTemplateSpec> resourceTemplates,
                      List<PromptSpec> prompts, boolean hasResources, boolean hasPrompts) {
        this.rpc = rpc;
        this.serverName = serverName;
        this.tools = tools;
        this.resources = resources;
        this.resourceTemplates = resourceTemplates;
        this.prompts = prompts;
        this.hasResources = hasResources;
        this.hasPrompts = hasPrompts;
    }

    /** 连接并握手;失败抛 IOException(上层警告跳过,不崩)。 */
    public static McpClient connect(Transport transport, String serverName) throws IOException {
        JsonRpcClient rpc = new JsonRpcClient(transport);
        try {
            return handshake(rpc, serverName);
        } catch (IOException | RuntimeException e) {
            // 握手失败必须关闭传输:stdio 场景会残留一个永不退出的子进程,
            // HTTP 场景会残留服务端会话(审查 round 28 修复)。
            try {
                transport.close();
            } catch (Exception suppressed) {
                e.addSuppressed(suppressed);
            }
            throw e;
        }
    }

    private static McpClient handshake(JsonRpcClient rpc, String serverName) throws IOException {
        ObjectNode params = JsonNodeFactory.instance.objectNode();
        params.put("protocolVersion", PROTOCOL_VERSION);
        ObjectNode capabilities = params.putObject("capabilities");
        capabilities.putObject("tools");
        ObjectNode clientInfo = params.putObject("clientInfo");
        clientInfo.put("name", "jcc");
        clientInfo.put("version", "0.4");
        JsonNode initResult = rpc.call("initialize", params);
        // 版本协商:以服务端应答为准(允许降级;我们用到的原语跨版本稳定)
        String negotiated = initResult.path("protocolVersion").asText(PROTOCOL_VERSION);
        rpc.notify("notifications/initialized", null);

        // server 能力:是否声明 resources / prompts(ADR-010:声明才注册包装工具)
        JsonNode serverCaps = initResult.path("capabilities");
        boolean hasResources = serverCaps.has("resources");
        boolean hasPrompts = serverCaps.has("prompts");

        List<ToolSpec> tools = new ArrayList<>();
        JsonNode listResult = rpc.call("tools/list", null);
        for (JsonNode tool : listResult.path("tools")) {
            tools.add(new ToolSpec(
                    tool.path("name").asText(),
                    tool.path("description").asText(""),
                    tool.path("inputSchema")));
        }

        List<ResourceSpec> resources = new ArrayList<>();
        List<ResourceTemplateSpec> templates = new ArrayList<>();
        if (hasResources) {
            JsonNode res = rpc.call("resources/list", null);
            for (JsonNode r : res.path("resources")) {
                resources.add(new ResourceSpec(
                        r.path("uri").asText(),
                        r.path("name").asText(""),
                        r.path("description").asText(""),
                        r.path("mimeType").asText("")));
            }
            try {
                JsonNode tpl = rpc.call("resources/templates/list", null);
                for (JsonNode t : tpl.path("resourceTemplates")) {
                    templates.add(new ResourceTemplateSpec(
                            t.path("uriTemplate").asText(),
                            t.path("name").asText(""),
                            t.path("description").asText("")));
                }
            } catch (McpProtocolException e) {
                // 模板列表非必须:server 未实现时忽略,不崩(容错)
                templates = List.of();
            }
        }

        List<PromptSpec> prompts = new ArrayList<>();
        if (hasPrompts) {
            JsonNode pr = rpc.call("prompts/list", null);
            for (JsonNode p : pr.path("prompts")) {
                prompts.add(new PromptSpec(p.path("name").asText(), p.path("description").asText("")));
            }
        }

        return new McpClient(rpc, serverName, tools, resources, templates, prompts, hasResources, hasPrompts);
    }

    public String serverName() {
        return serverName;
    }

    /** 服务端暴露的工具列表(不可变)。 */
    public List<ToolSpec> tools() {
        return Collections.unmodifiableList(tools);
    }

    /** 服务端暴露的资源列表(不可变;server 未声明 resources 时为空)。 */
    public List<ResourceSpec> resources() {
        return Collections.unmodifiableList(resources);
    }

    /** 服务端暴露的资源模板(不可变)。 */
    public List<ResourceTemplateSpec> resourceTemplates() {
        return Collections.unmodifiableList(resourceTemplates);
    }

    /** 服务端暴露的提示词列表(不可变;server 未声明 prompts 时为空)。 */
    public List<PromptSpec> prompts() {
        return Collections.unmodifiableList(prompts);
    }

    public boolean hasResources() {
        return hasResources;
    }

    public boolean hasPrompts() {
        return hasPrompts;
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

    /** 读资源内容(仅消费 text 块;blob/二进制跳过并计数,ADR-010 §4)。 */
    public String readResource(String uri) throws IOException {
        ObjectNode params = JsonNodeFactory.instance.objectNode();
        params.put("uri", uri);
        JsonNode result = rpc.call("resources/read", params);
        StringBuilder sb = new StringBuilder();
        int skipped = 0;
        for (JsonNode block : result.path("contents")) {
            String text = block.path("text").asText(null);
            if (text != null) {
                if (!sb.isEmpty()) {
                    sb.append('\n');
                }
                sb.append(text);
            } else if (block.has("blob")) {
                skipped++;
            }
        }
        if (skipped > 0) {
            if (!sb.isEmpty()) {
                sb.append('\n');
            }
            sb.append("(含 ").append(skipped).append(" 个非文本块,已跳过)");
        }
        return sb.toString();
    }

    /** 取提示词模板渲染结果(仅消费 text 消息;image/audio 跳过,ADR-010 §4)。 */
    public String getPrompt(String name, JsonNode arguments) throws IOException {
        ObjectNode params = JsonNodeFactory.instance.objectNode();
        params.put("name", name);
        if (arguments != null && arguments.isObject()) {
            params.set("arguments", arguments);
        }
        JsonNode result = rpc.call("prompts/get", params);
        StringBuilder sb = new StringBuilder();
        int skipped = 0;
        for (JsonNode message : result.path("messages")) {
            JsonNode content = message.path("content");
            String type = content.path("type").asText("");
            if ("text".equals(type)) {
                if (!sb.isEmpty()) {
                    sb.append('\n');
                }
                String role = message.path("role").asText("");
                if (!role.isBlank()) {
                    sb.append('[').append(role).append("] ");
                }
                sb.append(content.path("text").asText(""));
            } else if ("resource".equals(type)) {
                // 内嵌资源:递归取 text
                JsonNode res = content.path("resource");
                String resText = res.path("text").asText(null);
                if (resText != null) {
                    if (!sb.isEmpty()) {
                        sb.append('\n');
                    }
                    sb.append(resText);
                } else if (res.has("blob")) {
                    skipped++;
                }
            } else {
                skipped++;
            }
        }
        if (skipped > 0) {
            if (!sb.isEmpty()) {
                sb.append('\n');
            }
            sb.append("(含 ").append(skipped).append(" 个非文本消息块,已跳过)");
        }
        return sb.toString();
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