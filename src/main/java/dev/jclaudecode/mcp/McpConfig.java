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
 * MCP 配置读取(notes/15 §6 + notes/20 §4.3,沿用生态通用的 {@code .mcp.json} 约定):
 * 从 {@code <cwd>/.mcp.json} 解析 server 清单。
 * <pre>
 * {"mcpServers":{"名字":{"command":"...","args":[...]}}}          ← stdio(缺省)
 * {"mcpServers":{"名字":{"url":"https://...","headers":{...}}}}   ← Streamable HTTP
 * </pre>
 *
 * <p>设计取舍:
 * <ul>
 *   <li><b>永不抛受检异常</b>:文件缺失 → 视为"没配 MCP";解析失败 → 打印警告并返回空列表。
 *       配置是可选的增强项,一个坏掉的 {@code .mcp.json} 不应该让整个 Agent 起不来。</li>
 *   <li><b>url 优先于 command</b>:两者同时存在时按 HTTP 处理,因为 url 是更明确的意图表达。</li>
 *   <li><b>两者皆缺则跳过该条目</b>,且不报错:容忍配置里的占位 / 注释性条目。</li>
 * </ul>
 *
 * <p>协作方:解析结果交给 {@link Transports} 逐条建立连接。
 */
public final class McpConfig {

    /** 传输类型:STDIO = 子进程;HTTP = Streamable HTTP(含旧 HTTP+SSE 探测)。 */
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

    /**
     * 读取工作目录下的 MCP server 配置。
     *
     * <p>不抛受检异常:文件不存在、不是普通文件、JSON 解析失败,一律返回空列表
     * (解析失败会额外打印一行警告),保证"配置有问题"不至于中断启动。
     *
     * @param cwd 当前工作目录;会先转成绝对路径再拼 {@code .mcp.json}
     * @return server 清单;无配置或配置不可用时为空列表(不为 {@code null})
     */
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
                        // Streamable HTTP server(url 优先级高于 command):
                        // url 是更明确的意图表达,两者都写时以它为准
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
            // 只警告不抛出:配置是可选增强,坏配置不应阻止 Agent 启动
            System.err.println("[警告] .mcp.json 解析失败,已跳过 MCP: " + e.getMessage());
            return List.of();
        }
    }
}