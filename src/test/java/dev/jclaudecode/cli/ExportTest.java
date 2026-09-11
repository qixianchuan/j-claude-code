package dev.jclaudecode.cli;

import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import dev.jclaudecode.model.Role;
import dev.jclaudecode.session.Session;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 会话导出 /export(notes/373,阶段十 G61):
 * Markdown 结构、用户/助手/工具摘要渲染、默认名与指定名、内容摘要不全文。
 */
class ExportTest {

    @TempDir
    Path dir;

    @Test
    void exportRendersRolesAndToolSummaries() throws Exception {
        Session session = Session.open(dir.resolve("s.jsonl"));
        session.add(Message.userText("帮我看看 a.java"));
        session.add(Message.assistant(List.of(
                new ContentBlock.Text("我先读一下。"),
                new ContentBlock.ToolUse("call_1", "Read",
                        com.fasterxml.jackson.databind.node.JsonNodeFactory.instance
                                .objectNode().put("file_path", "a.java")))));
        // 超过 200 字符的工具输出:摘要必须截断,尾部标记不得出现
        String longOutput = "x".repeat(300) + "\nTAIL-MARKER-374";
        session.add(new Message(Role.USER, List.of(
                ContentBlock.ToolResult.ok("call_1", longOutput))));
        session.add(Message.assistant(List.of(new ContentBlock.Text("结论:没问题。"))));

        Path exported = Cli.exportMarkdown(session, dir, "export-test.md");

        assertEquals(dir.resolve("export-test.md"), exported);
        String md = Files.readString(exported, StandardCharsets.UTF_8);
        assertTrue(md.startsWith("# jcc 会话导出"));
        assertTrue(md.contains("## 用户") && md.contains("帮我看看 a.java"));
        assertTrue(md.contains("## 助手") && md.contains("我先读一下。"));
        assertTrue(md.contains("[工具调用] Read"));
        assertTrue(md.contains("[工具结果]"), "工具结果一行摘要");
        assertFalse(md.contains("TAIL-MARKER-374"), "超长工具输出必须截断,不全文倾倒");
        assertTrue(md.contains("结论:没问题。"));
    }

    @Test
    void exportDefaultNameUsesSessionId() throws Exception {
        Session session = Session.open(dir.resolve("s.jsonl"));
        session.add(Message.userText("hi"));

        Path exported = Cli.exportMarkdown(session, dir, null);

        assertTrue(exported.getFileName().toString().startsWith("jcc-export-"));
        assertTrue(exported.getFileName().toString().endsWith(".md"));
        assertTrue(Files.exists(exported));
    }
}
