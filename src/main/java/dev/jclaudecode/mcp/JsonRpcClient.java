package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;

/**
 * JSON-RPC 2.0 客户端(notes/15 §1):id 递增关联请求响应;
 * 忽略通知与其他 id 的响应;error 帧转 McpProtocolException。
 * 接收方发送批处理数组时(官方 MUST 支持接收)以坏帧跳过,不强解析。
 */
public final class JsonRpcClient {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final Transport transport;
    private int nextId;

    public JsonRpcClient(Transport transport) {
        this.transport = transport;
    }

    /** 发请求并等匹配 id 的响应。 */
    public JsonNode call(String method, JsonNode params) throws IOException {
        int id = ++nextId;
        ObjectNode request = MAPPER.createObjectNode();
        request.put("jsonrpc", "2.0");
        request.put("id", id);
        request.put("method", method);
        if (params != null && !params.isNull()) {
            request.set("params", params);
        }
        transport.send(request.toString());
        while (true) {
            String line = transport.receiveLine();
            // 传输返回 null 表示流已关闭;readTree(null) 抛的是 IllegalArgumentException
            // (未检查),会被 catch (IOException) 漏掉并穿透上层,故显式转换。
            if (line == null) {
                throw new IOException("MCP 传输返回空响应(流已关闭)");
            }
            JsonNode node;
            try {
                node = MAPPER.readTree(line);
            } catch (IOException e) {
                continue; // 坏帧/批处理数组:跳过
            }
            if (node == null || !node.has("id") || node.path("id").isNull()) {
                continue; // 通知(无 id)
            }
            if (node.path("id").asInt() != id) {
                continue; // 其它请求的响应(并发场景才可能出现;单线程即忽略)
            }
            if (node.has("error")) {
                JsonNode error = node.path("error");
                throw new McpProtocolException("JSON-RPC 错误 " + error.path("code").asInt()
                        + ": " + error.path("message").asText());
            }
            return node.path("result");
        }
    }

    /** 发通知(无 id,无需回执)。 */
    public void notify(String method, JsonNode params) throws IOException {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("jsonrpc", "2.0");
        node.put("method", method);
        if (params != null && !params.isNull()) {
            node.set("params", params);
        }
        transport.send(node.toString());
    }

    public void close() throws IOException {
        transport.close();
    }
}