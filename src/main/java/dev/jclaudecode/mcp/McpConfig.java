package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * MCP 配置(notes/15 §6,生态约定):读 <cwd>/.mcp.json
 * {"mcpServers":{"名字":{"command":"...","args":[...]}}}。
 * 文件缺失 → 无 MCP;解析失败 → 警告跳过(不崩)。
 */
public final class McpConfig {

    /** 一个 MCP 服务端:名字 + 启动命令(含参数)。 */
    public record Server(String name, List<String> command) {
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
                    String command = entry.getValue().path("command").asText("");
                    if (command.isBlank()) {
                        continue;
                    }
                    List<String> cmd = new ArrayList<>();
                    cmd.add(command);
                    for (JsonNode arg : entry.getValue().path("args")) {
                        cmd.add(arg.asText());
                    }
                    result.add(new Server(entry.getKey(), cmd));
                }
            }
            return result;
        } catch (IOException e) {
            System.err.println("[警告] .mcp.json 解析失败,已跳过 MCP: " + e.getMessage());
            return List.of();
        }
    }
}