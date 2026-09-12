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
        Path settingsPath = cwd.resolve(".jclaudecode/settings.json");
        Path mcpPath = cwd.resolve(".mcp.json");
        assertTrue(Files.exists(settingsPath), "应创建 settings.json(notes/379 起项目配置根为 .jclaudecode)");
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
        // notes/379 D3:hooks 示例随模板一起给出,否则用户不知道有 hooks 这回事
        assertTrue(settingsText.contains("PreToolUse"), "模板应含 hooks 示例(notes/379): " + settingsText);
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
    void createsAssetSkeletonUnderJclaudecode() {
        // notes/379 G65:此前只建 .jcc/,而技能/命令/角色读 .jclaudecode/——
        // 用户按提示放文件会放错地方。现在建的必须是真正会被读取的位置。
        assertFalse(Files.exists(cwd.resolve(".jclaudecode")), "初始无 .jclaudecode 目录");
        Cli.handleInitCommand(cwd, ps);
        Path asset = cwd.resolve(".jclaudecode");
        assertTrue(Files.isDirectory(asset), "应自动创建 .jclaudecode 目录");
        for (String sub : new String[]{"skills", "commands", "agents"}) {
            assertTrue(Files.isDirectory(asset.resolve(sub)),
                    "应创建 " + sub + "/ 骨架(用户可直接往里放文件)");
        }
    }

    @Test
    void hintsLegacyProjectLayoutWithoutMigrating() throws Exception {
        // 旧项目已有 .jcc/settings.json → /init 应提示但不搬数据(取舍原则 2:兼容优先)
        Path legacy = cwd.resolve(".jcc");
        Files.createDirectories(legacy);
        Files.writeString(legacy.resolve("settings.json"), "{}", StandardCharsets.UTF_8);

        Cli.handleInitCommand(cwd, ps);

        assertTrue(output().contains("旧设置") || output().contains("检测到"),
                "应提示检测到旧布局: " + output());
        assertTrue(Files.exists(legacy.resolve("settings.json")), "不得删除/搬走旧文件");
    }
}
