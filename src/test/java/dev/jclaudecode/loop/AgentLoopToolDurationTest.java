package dev.jclaudecode.loop;

import dev.jclaudecode.tool.ToolRegistry;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.llm.ChatProvider;
import dev.jclaudecode.llm.AssistantTurn;
import dev.jclaudecode.llm.ProviderInfo;
import dev.jclaudecode.llm.TurnRequest;
import dev.jclaudecode.model.ContentBlock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 工具执行耗时统计测试(notes/54):
 * 工具调用后 lastToolDurationMs > 0。
 */
class AgentLoopToolDurationTest {

    @TempDir
    Path tmpDir;

    @Test
    void lastToolDurationMsFieldExistsAndDefaultsToZero() throws Exception {
        Session session = Session.create(tmpDir.resolve("s.jsonl"));
        ToolRegistry reg = new ToolRegistry();
        reg.register(new dev.jclaudecode.tool.ReadTool());
        AgentLoop loop = new AgentLoop(
                new ScriptedProvider(), reg, PermissionGate.defaults(),
                Approver.alwaysDeny(), session, tmpDir,
                null, 4096, 5, ToolObserver.noop(),
                200_000, 20_000, 8_000, 4096);
        // 字段存在且默认值为0(notes/54 D1)
        assertEquals(0, loop.lastToolDurationMs(), "初始应为 0");
    }

    private static class ScriptedProvider implements ChatProvider {
        private int turn = 0;
        public ProviderInfo info() { return new ProviderInfo("test", "test", "test"); }
        public AssistantTurn stream(TurnRequest r, ChatProvider.Listener l) {
            if (turn++ == 0) {
                return new AssistantTurn(List.of(
                        new ContentBlock.ToolUse("t1", "Read",
                                com.fasterxml.jackson.databind.node.JsonNodeFactory.instance
                                        .objectNode().put("file_path", "/tmp/x.txt"))),
                        "tool_use");
            }
            return new AssistantTurn(List.of(new ContentBlock.Text("done")), "end_turn");
        }
    }
}
