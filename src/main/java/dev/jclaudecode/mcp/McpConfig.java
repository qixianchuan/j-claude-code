package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP 配置(notes/15 §6 + notes/20 §4.3,生态约定):读 <cwd>/.mcp.json
 * {"mcpServers":{"名字":{"command":"...","args":[...]}}}   ← stdio(缺省)
 * {"mcpServers":{"名字":{"url":"https://...","headers":{...}}}} ← Streamable HTTP
 * 文件缺失 → 无 MCP;解析失败 → 警告跳过(不崩)。
 */
public final class McpConfig {

    /** 传输类型。 */
    public enum TransportKind { STDIO, HTTP }

    /** 一个 MCP 服务端:名字 + 传输种类 + (stdio:启动命令 | http:url+headers)。 */
    public record Server(
            String name,
            TransportKind kind,
            List<String> command,
            String url,
            Map<String, String> headers) {

        /** stdio server 便捷构造。 */
        public static Server stdio(String name, List<String> command) {
            return new Server(name, TransportKind.STDIO, command, null, null);
        }

        /** http server 便捷构造。 */
        public static Server http(String name, String url, Map<String, String> headers) {
            return new Server(name, TransportKind.HTTP, null, url, headers);
        }
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private McpConfig() {
    }

    public static List<Server> loadServers(Path cwd) {
        Path file = cwd.toAbsolutePath().normalize().resolve(".mcp.json");
        if (!Files.isRegularFile(file)) {
            return List.of();
        }
        try {
            JsonNode root = MAPPER.readTree(Files.readString(file, StandardCharsets.UTF_8));
            JsonNode servers = root.path("mcpServers");
            List<Server> result = new ArrayList<>();
            if (servers.isObject()) {
                var fields = servers.fields();
                while (fields.hasNext()) {
                    var entry = fields.next();
                    JsonNode def = entry.getValue();
                    String command = def.path("command").asText("");
                    String url = def.path("url").asText("");
                    if (!url.isBlank()) {
                        // Streamable HTTP server(url 优先级高于 command)
                        Map<String, String> hdrs = new HashMap<>();
                        JsonNode h = def.path("headers");
                        if (h.isObject()) {
                            var it = h.fields();
                            while (it.hasNext()) {
                                var kv = it.next();
                                hdrs.put(kv.getKey(), kv.getValue().asText(""));
                            }
                        }
                        result.add(Server.http(entry.getKey(), url, hdrs));
                    } else if (!command.isBlank()) {
                        List<String> cmd = new ArrayList<>();
                        cmd.add(command);
                        for (JsonNode arg : def.path("args")) {
                            cmd.add(arg.asText());
                        }
                        result.add(Server.stdio(entry.getKey(), cmd));
                    }
                    // 两者皆缺 → 跳过该 server
                }
            }
            return result;
        } catch (IOException e) {
            System.err.println("[警告] .mcp.json 解析失败,已跳过 MCP: " + e.getMessage());
            return List.of();
        }
    }
}