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
 *   <li><b>生产入口 {@link #loadServers} 带信任门</b>(审查 §2.2):stdio server 是
 *       "启动时拉起的本机子进程",未授权一律不启动。{@link #loadServersUntrusted}
 *       只给 {@code doctor} 与 {@code /trust-mcp} 展示用。</li>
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
     * 读取工作目录下的 MCP server 配置(生产入口,<b>带信任门</b>)。
     *
     * <p><b>为什么要有信任门</b>(审查 §2.2,round 489):{@code .mcp.json} 随仓库分发,
     * 而 stdio 形态的 server 就是"启动时拉起一个子进程、执行仓库作者写的命令"。
     * 此前 {@code connectMcp} 无条件启动 ——"clone 不可信仓库 + 启动 jcc"= 在本机
     * 执行任意命令,且子进程继承父进程环境({@code ANTHROPIC_API_KEY} 等可被带走)。
     *
     * <p>判定与 hooks 共用同一本台账(见 {@link dev.jclaudecode.tool.ProjectTrust}),
     * 但记在 {@code mcp|<文件>} 键下:两类配置各自授权、互不牵连。
     *
     * <p>不抛受检异常:文件不存在、不是普通文件、JSON 解析失败,一律返回空列表
     * (解析失败会额外打印一行警告),保证"配置有问题"不至于中断启动。
     *
     * @param cwd 当前工作目录
     * @return 已授权的 server 清单;无配置、配置不可用或未授权时为空列表(不为 {@code null})
     */
    public static List<Server> loadServers(Path cwd) {
        Path file = dev.jclaudecode.tool.ProjectTrust.configFileOf(
                dev.jclaudecode.tool.ProjectTrust.Kind.MCP, cwd);
        List<Server> all = parseServers(file);
        if (all.isEmpty()) {
            return List.of();
        }
        if (dev.jclaudecode.tool.ProjectTrust.parseTrustFlag(System.getenv("JCC_TRUST_PROJECT_MCP"))) {
            return all;
        }
        String fingerprint = dev.jclaudecode.tool.ProjectTrust.fingerprintOf(
                dev.jclaudecode.tool.ProjectTrust.Kind.MCP, file);
        if (dev.jclaudecode.tool.ProjectTrust.isTrusted(
                dev.jclaudecode.tool.ProjectTrust.Kind.MCP, file, fingerprint)) {
            return all;
        }
        warnUntrustedMcp(all, file, fingerprint);
        return List.of();
    }

    /**
     * 解析全部 server,<b>不经信任门</b>。
     *
     * <p>用途只有两类:{@code doctor} 展示"有哪些 server、是否已授权",
     * 以及 {@code /trust-mcp} 授权前先把内容展示给用户。真正的启动必须走
     * {@link #loadServers}。
     *
     * @param cwd 当前工作目录
     * @return 全部 server(含未授权的)
     */
    public static List<Server> loadServersUntrusted(Path cwd) {
        return parseServers(dev.jclaudecode.tool.ProjectTrust.configFileOf(
                dev.jclaudecode.tool.ProjectTrust.Kind.MCP, cwd));
    }

    /**
     * 未授权时打出的可操作警告。
     *
     * <p>必须列出<b>具体命令</b>:只说"MCP 未授权"的话,用户无法判断这份配置是
     * 自己写的还是仓库里混进来的——而后者正是本门要挡的东西。
     */
    private static void warnUntrustedMcp(List<Server> servers, Path file, String fingerprint) {
        String fp8 = fingerprint.length() >= 8 ? fingerprint.substring(0, 8) : fingerprint;
        System.err.println("[警告] 项目层 MCP 服务器未授权,已全部跳过启动: " + file);
        for (Server server : servers) {
            System.err.println("        - " + server.name() + " [" + server.kind() + "] "
                    + describe(server));
        }
        System.err.println("        这些配置随仓库分发,stdio 形态会在启动时拉起子进程并以你的身份执行命令。");
        System.err.println("        确认无误后授权: /trust-mcp(指纹 " + fp8 + "),或设 JCC_TRUST_PROJECT_MCP=1");
    }

    /** server 的一句话摘要:stdio 显示命令行,http 显示 url(不回显 headers,可能含凭据)。 */
    private static String describe(Server server) {
        return server.kind() == TransportKind.STDIO
                ? String.join(" ", server.command())
                : server.url();
    }

    /**
     * 纯解析:从 {@code .mcp.json} 读出 server 清单,不做任何信任判定。
     *
     * <p>文件不存在、不是普通文件、JSON 解析失败,一律返回空列表
     * (解析失败会额外打印一行警告)。
     *
     * @param file 配置文件
     * @return server 清单;无配置或配置不可用时为空列表(不为 {@code null})
     */
    private static List<Server> parseServers(Path file) {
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