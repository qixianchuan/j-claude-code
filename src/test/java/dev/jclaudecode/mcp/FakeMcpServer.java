package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;

/**
 * 测试用 MCP server 桩(main 类,不做 JUnit 测试):
 * 逐行读 stdin 的 JSON-RPC,应答 initialize / tools/list / tools/call(echo)。
 * 供 McpStdioIntegrationTest 以真实子进程方式验证 stdio 全链路。
 */
public final class FakeMcpServer {

    private FakeMcpServer() {
    }

    public static void main(String[] args) throws IOException {
        ObjectMapper mapper = new ObjectMapper();
        try (BufferedReader in = new BufferedReader(
                     new InputStreamReader(System.in, StandardCharsets.UTF_8));
             PrintWriter out = new PrintWriter(
                     new OutputStreamWriter(System.out, StandardCharsets.UTF_8), true)) {
            String line;
            while ((line = in.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                JsonNode request = mapper.readTree(line);
                if (!request.has("id")) {
                    continue; // 通知:无需回执
                }
                int id = request.path("id").asInt();
                String method = request.path("method").asText();
                ObjectNode response = mapper.createObjectNode();
                response.put("jsonrpc", "2.0");
                response.put("id", id);
                switch (method) {
                    case "initialize" -> {
                        ObjectNode result = response.putObject("result");
                        result.put("protocolVersion", "2025-03-26");
                        result.putObject("capabilities").putObject("tools");
                        result.putObject("serverInfo").put("name", "fake").put("version", "1.0");
                    }
                    case "tools/list" -> {
                        ObjectNode result = response.putObject("result");
                        ArrayNode tools = result.putArray("tools");
                        ObjectNode echo = tools.addObject();
                        echo.put("name", "echo");
                        echo.put("description", "echo text");
                        ObjectNode schema = echo.putObject("inputSchema");
                        schema.put("type", "object");
                        schema.putObject("properties").putObject("text").put("type", "string");
                    }
                    case "tools/call" -> {
                        String toolName = request.path("params").path("name").asText();
                        ObjectNode result = response.putObject("result");
                        ArrayNode content = result.putArray("content");
                        if ("echo".equals(toolName)) {
                            content.addObject().put("type", "text").put("text",
                                    "echo:" + request.path("params").path("arguments").path("text").asText());
                        } else {
                            result.put("isError", true);
                            content.addObject().put("type", "text").put("text", "unknown tool");
                        }
                    }
                    default -> {
                        ObjectNode error = response.putObject("error");
                        error.put("code", -32601);
                        error.put("message", "method not found: " + method);
                    }
                }
                out.println(mapper.writeValueAsString(response));
            }
        }
    }
}