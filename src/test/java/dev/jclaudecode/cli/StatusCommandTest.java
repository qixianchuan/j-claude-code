package dev.jclaudecode.cli;

import dev.jclaudecode.TestProvider;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.PermissionGate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** /status 状态一览测试(notes/193,round 252)。 */
class StatusCommandTest {

    @Test
    void printStatusShowsCoreState(@TempDir Path dir) throws Exception {
        TestProvider provider = new TestProvider(false);
        Session session = Session.create(dir);
        session.add(dev.jclaudecode.model.Message.userText("第一条"));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Cli.printStatus(provider, session, PermissionGate.defaults(), true,
                new PrintStream(out, true, StandardCharsets.UTF_8));
        String text = out.toString(StandardCharsets.UTF_8);

        assertTrue(text.contains("[status]"), "应以 [status] 开头: " + text);
        assertTrue(text.contains("provider/model: test / test-model"),
                "应含 provider/model: " + text);
        assertTrue(text.contains("permission mode: normal"),
                "默认应为 normal 模式: " + text);
        assertTrue(text.contains("session: "), "应含会话 id 行: " + text);
        assertTrue(text.contains(session.messages().size() + " 条消息"),
                "应含与实际一致的消息数: " + text);
        assertTrue(text.contains("context: "), "应含上下文占用行: " + text);
        assertTrue(text.contains("tokens"), "上下文行应为 TokenEstimator 口径: " + text);
    }

    @Test
    void printStatusReflectsPlanMode(@TempDir Path dir) throws Exception {
        TestProvider provider = new TestProvider(false);
        Session session = Session.create(dir);
        PermissionGate gate = PermissionGate.defaults();
        gate.setPlanMode(true);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Cli.printStatus(provider, session, gate, true,
                new PrintStream(out, true, StandardCharsets.UTF_8));
        String text = out.toString(StandardCharsets.UTF_8);

        assertTrue(text.contains("plan(只读探索)"), "plan 模式应显示: " + text);
    }

    @Test
    void statusLinesSharedSingleSourceOfTruth(@TempDir Path dir) throws Exception {
        // G21 接入验证(notes/200 D3,round 263):CLI 与 TUI 共用 statusLines——5 行固定结构
        TestProvider provider = new TestProvider(false);
        Session session = Session.create(dir);
        session.add(dev.jclaudecode.model.Message.userText("一条"));

        var lines = Cli.statusLines(provider, session, PermissionGate.defaults(), true, "default");

        assertEquals(5, lines.size(), "应为 5 行固定结构(notes/200 D3): " + lines);
        assertTrue(lines.get(0).startsWith("provider/model: test / test-model"));
        assertTrue(lines.get(1).startsWith("permission mode: normal"));
        assertTrue(lines.get(2).contains(session.messages().size() + " 条消息"));
        assertTrue(lines.get(3).startsWith("context: "), "第 4 行应为上下文占用: " + lines.get(3));
        assertEquals("theme: default", lines.get(4), "主题行应取调用方传入值");
    }
}
