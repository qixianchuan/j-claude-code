package dev.jclaudecode.mcp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * .mcp.json 配置加载测试(notes/15 §6):解析/缺失/坏文件容错。
 *
 * <p><b>为什么这几个解析用例走 {@code loadServersUntrusted}</b>(round 489):
 * {@code loadServers} 现在带信任门,未授权的 server 一律不返回。而本类断言的是
 * "配置怎么被解析成 Server"——与信任正交。让它们碰信任门,就等于把两个关注点
 * 焊在一条用例里:门一改,解析用例跟着红,红的原因却不是解析。
 * 信任门自身的断言见 {@code ProjectMcpTrustTest}。
 */
class McpConfigTest {

    @TempDir
    Path dir;

    @Test
    void loadsServersFromConfigFile() throws Exception {
        Files.writeString(dir.resolve(".mcp.json"),
                "{\"mcpServers\":{\"fs\":{\"command\":\"npx\",\"args\":[\"-y\",\"@modelcontextprotocol/server-filesystem\",\"/tmp\"]},\"calc\":{\"command\":\"java\",\"args\":[\"-jar\",\"calc.jar\"]}}}");

        List<McpConfig.Server> servers = McpConfig.loadServersUntrusted(dir);

        assertEquals(2, servers.size());
        McpConfig.Server fs = servers.stream().filter(s -> s.name().equals("fs")).findFirst().orElseThrow();
        assertEquals("npx", fs.command().get(0));
        assertEquals(List.of("-y", "@modelcontextprotocol/server-filesystem", "/tmp"),
                fs.command().subList(1, fs.command().size()));
    }

    @Test
    void missingFileYieldsEmpty() {
        assertTrue(McpConfig.loadServersUntrusted(dir).isEmpty());
    }

    @Test
    void brokenFileYieldsEmptyWithWarning() throws Exception {
        Files.writeString(dir.resolve(".mcp.json"), "{broken,");
        assertTrue(McpConfig.loadServersUntrusted(dir).isEmpty());
    }

    @Test
    void serverWithoutCommandIsSkipped() throws Exception {
        Files.writeString(dir.resolve(".mcp.json"),
                "{\"mcpServers\":{\"ghost\":{\"args\":[]},\"ok\":{\"command\":\"echo\",\"args\":[]}}}");
        List<McpConfig.Server> servers = McpConfig.loadServersUntrusted(dir);
        assertEquals(1, servers.size());
        assertEquals("ok", servers.get(0).name());
    }

    @Test
    void loadsHttpServerWithHeaders() throws Exception {
        // Streamable HTTP server:url + headers(notes/20 §4.3)
        Files.writeString(dir.resolve(".mcp.json"),
                "{\"mcpServers\":{\"remote\":{\"url\":\"https://example.com/mcp\","
                        + "\"headers\":{\"Authorization\":\"Bearer token-123\"}},"
                        + "\"fs\":{\"command\":\"npx\",\"args\":[]}}}");

        List<McpConfig.Server> servers = McpConfig.loadServersUntrusted(dir);

        assertEquals(2, servers.size());
        McpConfig.Server remote = servers.stream().filter(s -> s.name().equals("remote")).findFirst().orElseThrow();
        assertEquals(McpConfig.TransportKind.HTTP, remote.kind());
        assertEquals("https://example.com/mcp", remote.url());
        assertNotNull(remote.headers());
        assertEquals("Bearer token-123", remote.headers().get("Authorization"));
    }
}