package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;

/**
 * 反馈式传输:按最后一条发送的请求自动生成响应(单线程请求/响应模拟 MCP server)。
 * 覆盖 initialize / tools/list / tools/call(echo 与 fail(isError))。
 */
final class FeedbackTransport implements Transport {

    static final ObjectMapper MAPPER = new ObjectMapper();

    final List<String> sent = new ArrayList<>();

    @Override
    public void send(String jsonLine) {
        sent.add(jsonLine);
    }

    @Override
    public String receiveLine() throws java.io.IOException {
        JsonNode last = MAPPER.readTree(sent.get(sent.size() - 1));
        int id = last.path("id").asInt();
        String method = last.path("method").asText();
        ObjectNode resp = MAPPER.createObjectNode();
        resp.put("jsonrpc", "2.0");
        resp.put("id", id);
        switch (method) {
            case "initialize" -> {
                ObjectNode r = resp.putObject("result");
                r.put("protocolVersion", "2025-03-26");
                r.putObject("capabilities").putObject("tools");
                r.putObject("serverInfo").put("name", "fake").put("version", "1.0");
            }
            case "tools/list" -> {
                ObjectNode r = resp.putObject("result");
                ArrayNode tools = r.putArray("tools");
                ObjectNode echo = tools.addObject();
                echo.put("name", "echo");
                echo.put("description", "echo text");
                echo.putObject("inputSchema").put("type", "object");
                ObjectNode add = tools.addObject();
                add.put("name", "add");
                add.put("description", "add numbers");
                add.putObject("inputSchema").put("type", "object");
            }
            case "tools/call" -> {
                String toolName = last.path("params").path("name").asText();
                ObjectNode r = resp.putObject("result");
                ArrayNode content = r.putArray("content");
                if ("echo".equals(toolName)) {
                    content.addObject().put("type", "text")
                            .put("text", "echo:" + last.path("params").path("arguments").path("text").asText());
                } else if ("fail".equals(toolName)) {
                    r.put("isError", true);
                    content.addObject().put("type", "text").put("text", "boom: tool failed");
                } else {
                    content.addObject().put("type", "text").put("text", "unknown tool");
                }
            }
            default -> {
                ObjectNode error = resp.putObject("error");
                error.put("code", -32601);
                error.put("message", "method not found: " + method);
            }
        }
        return MAPPER.writeValueAsString(resp);
    }

    @Override
    public void close() {
    }
}