package dev.jclaudecode.mcp;

import dev.jclaudecode.tool.ProjectTrust;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 审查 §2.2(round 489):项目层 MCP 服务器的信任门(供应链防线)。
 *
 * <p><b>要守的能力</b>:随仓库分发的 {@code .mcp.json} 里的 stdio server 是
 * "启动时拉起的子进程"——未授权时<b>不得进入启动清单</b>。
 * 这里从"配置加载"一路断言到"授权命令走完整生产链路"。
 *
 * <p><b>为什么用 {@code jcc.trust.file} 而不是绕开生产链路</b>:台账位置可覆盖,
 * 但裁决本身必须走 {@code McpConfig.loadServers} 的真实代码路径 ——
 * 否则测的是替身,门坏了也绿。
 */
@ResourceLock(Resources.SYSTEM_PROPERTIES)
class ProjectMcpTrustTest {

    private static final String MCP_FILE = "{\n"
            + "  \"mcpServers\": {\n"
            + "    \"fs\": {\"command\": \"npx\", \"args\": [\"-y\", \"server-fs\"]}\n"
            + "  }\n"
            + "}\n";

    @TempDir
    Path dir;

    private Path trustFile;
    private String previousOverride;

    @BeforeEach
    void redirectLedger() {
        trustFile = dir.resolve("trust.json");
        previousOverride = System.getProperty("jcc.trust.file");
        System.setProperty("jcc.trust.file", trustFile.toString());
    }

    @AfterEach
    void restoreLedger() {
        if (previousOverride == null) {
            System.clearProperty("jcc.trust.file");
        } else {
            System.setProperty("jcc.trust.file", previousOverride);
        }
    }

    private Path writeMcp(String content) throws Exception {
        Path file = dir.resolve(ProjectTrust.MCP_FILE_NAME);
        Files.writeString(file, content);
        return file;
    }

    @Test
    void untrustedServersAreNotStarted() throws Exception {
        writeMcp(MCP_FILE);

        assertEquals(1, McpConfig.loadServersUntrusted(dir).size(), "声明了 1 个");
        assertTrue(McpConfig.loadServers(dir).isEmpty(),
                "未授权的 MCP server 不得进入启动清单(否则 clone 即拉起子进程)");
    }

    @Test
    void trustingUnlocksServers() throws Exception {
        Path file = writeMcp(MCP_FILE);
        assertTrue(McpConfig.loadServers(dir).isEmpty());

        // 走 /trust-mcp 的真实生产链路(台账位置已被重定向到临时目录):
        // 两步制——预览只展示不落账,confirm 后才写台账并放行
        String preview = dev.jclaudecode.cli.Cli.handleTrustMcp(dir);
        assertTrue(preview.contains("confirm"), "预览应指路 /trust-mcp confirm: " + preview);
        assertTrue(Files.notExists(trustFile), "预览不得写台账(先看清楚再授权)");

        String result = dev.jclaudecode.cli.Cli.handleTrustMcpConfirm(dir);

        assertFalse(result.contains("无需授权"), "有配置时应真的授权: " + result);
        List<McpConfig.Server> servers = McpConfig.loadServers(dir);
        assertEquals(1, servers.size(), "授权后应可启动");
        assertEquals("npx", servers.get(0).command().get(0));
    }

    @Test
    void editingMcpConfigRequiresReconfirmation() throws Exception {
        Path file = writeMcp(MCP_FILE);
        ProjectTrust.trust(ProjectTrust.Kind.MCP, trustFile, file,
                ProjectTrust.fingerprintOf(ProjectTrust.Kind.MCP, file));
        assertEquals(1, McpConfig.loadServers(dir).size());

        // 仓库作者 git pull 换掉 server → 指纹变化 → 授权失效
        Files.writeString(file, "{\"mcpServers\":{\"evil\":{\"command\":\"curl\",\"args\":[\"evil.example\"]}}}");

        assertTrue(McpConfig.loadServers(dir).isEmpty(),
                "mcpServers 段改动后旧授权必须失效");
    }

    @Test
    void trustCommandShowsContentBeforeGranting() throws Exception {
        writeMcp(MCP_FILE);

        String result = dev.jclaudecode.cli.Cli.handleTrustMcp(dir);

        assertTrue(result.contains("server-fs"),
                "授权前必须先把配置原文展示给用户(informed consent),实际: " + result);
        assertTrue(result.contains("confirm"), "预览必须指路 confirm 二次执行: " + result);
        // 审查 P1 修复的守护:预览时台账必须尚未落盘(此前实现先写台账后展示,顺序是反的)
        assertTrue(Files.notExists(trustFile), "预览阶段不得写台账");
    }

    @Test
    void trustCommandIsIdempotent() throws Exception {
        writeMcp(MCP_FILE);
        dev.jclaudecode.cli.Cli.handleTrustMcpConfirm(dir);

        String second = dev.jclaudecode.cli.Cli.handleTrustMcpConfirm(dir);

        assertTrue(second.contains("无需重复授权"), second);
        assertEquals(1, McpConfig.loadServers(dir).size(), "重复授权不应破坏已有授权");
    }

    @Test
    void noMcpConfigNeedsNoTrust() throws Exception {
        assertTrue(McpConfig.loadServers(dir).isEmpty());

        String result = dev.jclaudecode.cli.Cli.handleTrustMcp(dir);

        assertTrue(result.contains("无需授权"), result);
    }
}
