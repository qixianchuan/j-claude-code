package dev.jclaudecode.mcp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** .mcp.json 配置加载测试(notes/15 §6):解析/缺失/坏文件容错。 */
class McpConfigTest {

    @TempDir
    Path dir;

    @Test
    void loadsServersFromConfigFile() throws Exception {
        Files.writeString(dir.resolve(".mcp.json"),
                "{\"mcpServers\":{\"fs\":{\"command\":\"npx\",\"args\":[\"-y\",\"@modelcontextprotocol/server-filesystem\",\"/tmp\"]},\"calc\":{\"command\":\"java\",\"args\":[\"-jar\",\"calc.jar\"]}}}");

        List<McpConfig.Server> servers = McpConfig.loadServers(dir);

        assertEquals(2, servers.size());
        McpConfig.Server fs = servers.stream().filter(s -> s.name().equals("fs")).findFirst().orElseThrow();
        assertEquals("npx", fs.command().get(0));
        assertEquals(List.of("-y", "@modelcontextprotocol/server-filesystem", "/tmp"),
                fs.command().subList(1, fs.command().size()));
    }

    @Test
    void missingFileYieldsEmpty() {
        assertTrue(McpConfig.loadServers(dir).isEmpty());
    }

    @Test
    void brokenFileYieldsEmptyWithWarning() throws Exception {
        Files.writeString(dir.resolve(".mcp.json"), "{broken,");
        assertTrue(McpConfig.loadServers(dir).isEmpty());
    }

    @Test
    void serverWithoutCommandIsSkipped() throws Exception {
        Files.writeString(dir.resolve(".mcp.json"),
                "{\"mcpServers\":{\"ghost\":{\"args\":[]},\"ok\":{\"command\":\"echo\",\"args\":[]}}}");
        List<McpConfig.Server> servers = McpConfig.loadServers(dir);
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

        List<McpConfig.Server> servers = McpConfig.loadServers(dir);

        assertEquals(2, servers.size());
        McpConfig.Server remote = servers.stream().filter(s -> s.name().equals("remote")).findFirst().orElseThrow();
        assertEquals(McpConfig.TransportKind.HTTP, remote.kind());
        assertEquals("https://example.com/mcp", remote.url());
        assertNotNull(remote.headers());
        assertEquals("Bearer token-123", remote.headers().get("Authorization"));
    }
}