package dev.jclaudecode.loop;

import dev.jclaudecode.TestProvider;
import dev.jclaudecode.cli.SlashHandlers;
import dev.jclaudecode.cli.SlashOutput;
import dev.jclaudecode.model.Message;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 45 批（§2.8 第三阶段）：/compact 共享 handler 的成功路径——真实 AgentLoop 压缩后
 * REPL 多行明细与 TUI 单行摘要各取一槽。
 */
class SlashHandlersCompactTest {

    @TempDir
    Path dir;

    @Test
    void compactSuccessReturnsReplDetailsAndTuiSummary() throws Exception {
        Session session = Session.open(dir.resolve("compact.jsonl"));
        for (int i = 0; i < 5; i++) {
            session.add(Message.userText("早期历史消息,内容较长,用来抬高 token 估算。"
                    + "x".repeat(200) + i));
        }
        AgentLoop loop = new AgentLoop(
                new TestProvider(false), new ToolRegistry(), PermissionGate.defaults(),
                Approver.alwaysDeny(), session, dir, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS, ToolObserver.noop(),
                100, 20, 50, 4096);

        SlashOutput out = SlashHandlers.compact(loop, null);

        assertTrue(out.full().startsWith("[已压缩] "), out.full());
        assertTrue(out.full().contains(" → "), out.full());
        assertTrue(out.full().contains("token(省 "), out.full());
        assertTrue(out.notice().startsWith("(已压缩: "), out.notice());
        assertTrue(out.notice().endsWith(" token)"), out.notice());
        assertFalse(out.notice().contains("\n"), "compact notice 必须单行");
    }
}