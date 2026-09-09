package dev.jclaudecode.cli;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * /init 初始化脚手架测试(FR-09 / round 35 / notes/36):
 * 验证模板文件创建、已存在跳过、目录自动创建、JSON 合法。
 */
class InitCommandTest {

    @TempDir
    Path cwd;

    private ByteArrayOutputStream out;
    private PrintStream ps;

    @BeforeEach
    void setUp() {
        out = new ByteArrayOutputStream();
        ps = new PrintStream(out, true, StandardCharsets.UTF_8);
    }

    private String output() {
        return out.toString(StandardCharsets.UTF_8);
    }

    @Test
    void createsSettingsAndMcpFiles() throws Exception {
        Cli.handleInitCommand(cwd, ps);
        Path settingsPath = cwd.resolve(".jcc/settings.json");
        Path mcpPath = cwd.resolve(".mcp.json");
        assertTrue(Files.exists(settingsPath), "应创建 settings.json");
        assertTrue(Files.exists(mcpPath), "应创建 .mcp.json");
        // 验证 JSON 合法性
        assertDoesNotThrow(() -> new com.fasterxml.jackson.databind.ObjectMapper().readTree(Files.readString(settingsPath)));
        assertDoesNotThrow(() -> new com.fasterxml.jackson.databind.ObjectMapper().readTree(Files.readString(mcpPath)));
        assertTrue(output().contains("已创建"), "应输出创建确认");
        // 模板内容断言(notes/137 D1):deny 正则示例(R158) + systemAppend 示例(R148)
        String settingsText = Files.readString(settingsPath);
        assertTrue(settingsText.contains("git push"), "模板应含 deny 正则示例: " + settingsText);
        assertTrue(settingsText.contains("systemAppend"), "模板应含 systemAppend 示例: " + settingsText);
        assertTrue(settingsText.contains("你可以用中文回复"), "systemAppend 示例应有中文示例值: " + settingsText);
        // R226(notes/178 D1):模板应含 MCP OAuth 认证示例
        assertTrue(settingsText.contains("_mcpAuth"), "模板应含 _mcpAuth 示例(notes/178 D1): " + settingsText);
    }

    @Test
    void skipsExistingFiles() {
        // 先创建
        Cli.handleInitCommand(cwd, ps);
        out.reset();
        // 再次调用→跳过
        Cli.handleInitCommand(cwd, ps);
        assertTrue(output().contains("已存在"), "已存在文件应提示跳过");
    }

    @Test
    void createsJccDirectoryIfMissing() {
        assertFalse(Files.exists(cwd.resolve(".jcc")), "初始无 .jcc 目录");
        Cli.handleInitCommand(cwd, ps);
        assertTrue(Files.isDirectory(cwd.resolve(".jcc")), "应自动创建 .jcc 目录");
    }
}
