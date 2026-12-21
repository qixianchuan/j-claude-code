package dev.jclaudecode.cli;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** 第 27 批：斜杠命令匹配/别名/参数边界的单一来源直测（不驱动 UI）。 */
class SlashCommandsTest {

    @Test
    void everySpecNameAndAliasParsesToCanonicalName() {
        for (SlashCommands.Entry entry : SlashCommands.ALL) {
            assertEquals(new SlashCommands.Invocation(entry.name(), ""),
                    SlashCommands.parse(entry.name()), "主名应解析为无参调用: " + entry.name());
            for (String alias : entry.aliases()) {
                assertEquals(new SlashCommands.Invocation(entry.name(), ""),
                        SlashCommands.parse(alias), "别名应归一化到主名: " + alias);
            }
        }
    }

    @Test
    void anyArgCommandsSplitCanonicalNameAndTrimmedArg() {
        assertEquals(new SlashCommands.Invocation("/goal", "status"), SlashCommands.parse("/goal status"));
        assertEquals(new SlashCommands.Invocation("/goal", "status"), SlashCommands.parse("  /goal   status  "));
        assertEquals(new SlashCommands.Invocation("/models", "fake-model"), SlashCommands.parse("/models fake-model"));
        assertEquals(new SlashCommands.Invocation("/model", "gpt-4o"), SlashCommands.parse("/model gpt-4o"));
        assertEquals(new SlashCommands.Invocation("/diff", "a b.txt"), SlashCommands.parse("/diff a b.txt"));
        assertEquals(new SlashCommands.Invocation("/tasks", "kill 2"), SlashCommands.parse("/tasks kill 2"));
        assertEquals(new SlashCommands.Invocation("/doctor", "net"), SlashCommands.parse("/doctor net"));
        assertEquals(new SlashCommands.Invocation("/usage", "--detail"), SlashCommands.parse("/usage --detail"));
        assertEquals(new SlashCommands.Invocation("/usage", "--detail all"), SlashCommands.parse("/usage --detail all"));
        assertEquals(new SlashCommands.Invocation("/usage", "--rebuild"), SlashCommands.parse("/usage --rebuild"));
        assertEquals(new SlashCommands.Invocation("/usage", "bogus"), SlashCommands.parse("/usage bogus"));
        assertEquals(new SlashCommands.Invocation("/exit", ""), SlashCommands.parse(" /quit "));
    }

    @Test
    void exactOnlyCommandsRejectTrailingArgs() {
        for (String invocation : List.of(
                "/help x", "/status x", "/todo x", "/mcp x", "/clear x",
                "/init x", "/plan x", "/exit x", "/quit x", "/history x")) {
            assertNull(SlashCommands.parse(invocation), "无参命令不应接受参数: " + invocation);
        }
    }

    @Test
    void trustCommandsOnlyAcceptExactConfirm() {
        assertEquals(new SlashCommands.Invocation("/trust-hooks", ""), SlashCommands.parse("/trust-hooks"));
        assertEquals(new SlashCommands.Invocation("/trust-hooks", "confirm"), SlashCommands.parse("/trust-hooks confirm"));
        assertEquals(new SlashCommands.Invocation("/trust-mcp", ""), SlashCommands.parse("/trust-mcp"));
        assertEquals(new SlashCommands.Invocation("/trust-mcp", "confirm"), SlashCommands.parse("/trust-mcp confirm"));
        for (String bad : List.of(
                "/trust-hooks  confirm", "/trust-hooks confirm x", "/trust-hooks other",
                "/trust-mcp  confirm", "/trust-mcp confirm x", "/trust-mcp other")) {
            assertNull(SlashCommands.parse(bad), "信任命令只接受严格 confirm: " + bad);
        }
    }

    @Test
    void nonCommandsAndUnknownReturnNull() {
        assertNull(SlashCommands.parse(null));
        assertNull(SlashCommands.parse(""));
        assertNull(SlashCommands.parse("   "));
        assertNull(SlashCommands.parse("hello"));
        assertNull(SlashCommands.parse("/nope"));
        assertNull(SlashCommands.parse("/nope arg"));
        assertNull(SlashCommands.parse("/Help"));
    }
}
