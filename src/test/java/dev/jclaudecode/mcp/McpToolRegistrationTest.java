package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import dev.jclaudecode.tool.Tool;
import dev.jclaudecode.tool.ToolContext;
import dev.jclaudecode.tool.ToolResult;
import dev.jclaudecode.tool.ToolSpec;
import dev.jclaudecode.tool.ToolRegistry;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * MCP 工具注册/注销的命名契约(R539 复审)。
 *
 * <p><b>修的缺陷</b>:注册名是<b>净化后</b>的 server 名 + {@code "_"} + 工具名
 * ({@link McpTool#registeredToolName},把 {@code .} / 空格 / 中文统一换成 {@code '_'}),
 * 而 TUI 侧在 {@code tools/list_changed} 刷新时用 {@code server.name() + "_" + tool.name()}
 * 手拼**原始**名去注销。两者在 server 名含特殊字符时不等 → 旧工具注销不掉、新工具再注册,
 * 工具表出现重复条目(发给模型的 tools 数组变胖,还可能选错工具)。
 *
 * <p>为什么会漏:该路径在 {@code tui} 包(行覆盖长期偏低),且"注册名必须净化"这条规则
 * 只写在注释里,没有机制强制调用方使用。本轮把注册/注销/告警一并收敛到 {@link McpTool},
 * 并用下面第二条用例(源码级断言)防止再退化成手拼。
 */
class McpToolRegistrationTest {

    /** 最小假工具:只为占住一个注册名,不参与执行。 */
    private static Tool named(String name) {
        return new Tool() {
            @Override
            public ToolSpec spec() {
                return new ToolSpec(name, "", null, false, false);
            }

            @Override
            public ToolResult invoke(ToolContext ctx, JsonNode input) {
                throw new UnsupportedOperationException("测试替身,不应被调用");
            }
        };
    }

    @Test
    void unregisterUsesSanitizedNameSoRefreshLeavesNoGhost() {
        ToolRegistry registry = new ToolRegistry();
        String key = McpTool.registeredToolName("my.server", "echo");
        // 净化前提:server 名里的 '.' 变成 '_'
        assertTrue(key.startsWith("my_server_"), "前提:注册名已净化,实际 " + key);
        registry.register(named(key));
        assertNotNull(registry.get(key), "注册后应能按净化名取到");

        assertTrue(McpTool.unregister(registry, "my.server", "echo"),
                "应按净化后的注册名注销(与注册同源)");
        assertNull(registry.get(key), "注销后不得残留幽灵工具");
    }

    @Test
    void unregisterWithUnsanitizedNameFindsNothing() {
        // 反证:若谁再手拼原始名(含 '.'),注销必然落空 —— 这正是修复前的 TUI 行为。
        ToolRegistry registry = new ToolRegistry();
        String key = McpTool.registeredToolName("my.server", "echo");
        registry.register(named(key));
        assertFalse(registry.unregister("my.server_echo"),
                "原始名 'my.server_echo' 与净化名不同,不应命中 —— 手拼就会漏注销");
        assertNotNull(registry.get(key), "工具仍在,证明漏注销");
    }

    @Test
    void tuiMustNotHandBuildMcpToolName() throws Exception {
        String src = Files.readString(
                Path.of("src/main/java/dev/jclaudecode/tui/Fullscreen.java"), StandardCharsets.UTF_8);
        // 断言"调用形态"而不是某个字面写法:只匹配 server.name() + "_" + t.name() 的话,
        // 改成 server.name().replace('.', '_') + "_" + t.name() 或拆成两行就能绕过。
        // 这里要求 tools.unregister( 的实参里**不出现任何 '+' 拼接** —— 名字只能来自
        // McpTool.unregister / registeredToolName 这类权威方法。
        java.util.regex.Pattern handBuilt =
                java.util.regex.Pattern.compile("tools\\.unregister\\([^)]*\\+");
        assertFalse(handBuilt.matcher(src).find(),
                "TUI 的 tools.unregister 实参不得用 '+' 拼名字:名字必须来自 McpTool.unregister"
                        + "(与注册名同源),否则 tools/list_changed 刷新会留下幽灵工具(R539)");
        assertTrue(src.contains("McpTool.unregister(tools, server.name(), t.name())"),
                "TUI 的 list_changed 刷新应走 McpTool.unregister(与注册名同源)");
    }

    @Test
    void registeredNameIsAlwaysValidAnthropicToolName() {
        // R543(P1-1)：净化此前只做了一半 —— server 名净化截 40，toolName 却原样拼接且无总长
        // 上限，而同文件注释自己写着"不净化会让每轮请求 400 且不可重试"。现实里 server 声明的
        // 工具名常含 . / 空格 / 中文 / :（如 `GitHub: Create Issue`），一旦接入就是每轮 400；
        // OpenAI 侧网关多宽容，于是表现为"同一个 server 在 OpenAI 能用、在 Claude 全线崩"。
        String n = McpTool.registeredToolName("我的服务器", "query.data: 全部");
        assertTrue(java.util.regex.Pattern.matches("[a-zA-Z0-9_-]{1,128}", n),
                "注册名必须满足 Anthropic 的 [a-zA-Z0-9_-]{1,128}，实际: " + n);
        assertTrue(McpTool.registeredToolName("s".repeat(40), "t".repeat(300)).length() <= 128,
                "总长必须有上限 —— server 截 40 而 toolName 不截等于没设上限");
        assertEquals("mcp_unnamed", McpTool.registeredToolName(null, null),
                "两侧都缺失时也要得到合法且确定的名字（server 回退 mcp、tool 回退 unnamed）");
        String allIllegal = McpTool.registeredToolName("***", "???");
        assertTrue(java.util.regex.Pattern.matches("[a-zA-Z0-9_-]{1,128}", allIllegal),
                "全非法字符也必须产出合法名（转 '_'、不产生空段）: " + allIllegal);
    }
}
