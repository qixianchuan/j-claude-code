package dev.jclaudecode.loop;

import dev.jclaudecode.llm.AssistantTurn;
import dev.jclaudecode.llm.ChatProvider;
import dev.jclaudecode.llm.ProviderInfo;
import dev.jclaudecode.llm.TurnRequest;
import dev.jclaudecode.llm.Usage;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.session.UsageRecord;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 65 批：补齐 {@code AgentLoop.recordUsage → Session.addUsage} 的真实链路守护。
 *
 * <p>此前只有 Session 层的单测，没有断言一次真实 {@code runOnce} 结束后：
 * 实测/估算分支都会落一行 {@code type=usage}，provider/model 字段带上，且该行位于
 * 对应的 assistant 消息之后（而不是游离或被改写到文件最前）。</p>
 */
class AgentLoopUsagePersistenceTest {

    @TempDir
    Path dir;

    private static ChatProvider provider(Usage usage) {
        return new ChatProvider() {
            @Override
            public ProviderInfo info() {
                return new ProviderInfo("test-provider", "test", "test-model");
            }

            @Override
            public AssistantTurn stream(TurnRequest request, ChatProvider.Listener listener) {
                return new AssistantTurn(List.of(new ContentBlock.Text("完成")), "end_turn", usage);
            }
        };
    }

    private AgentLoop loop(Session session, ChatProvider provider) {
        return new AgentLoop(provider, new ToolRegistry(), PermissionGate.defaults(),
                Approver.alwaysAllow(), session, dir, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS);
    }

    @Test
    void measuredTurnPersistsUsageRowAfterAssistantMessage() throws Exception {
        Session session = Session.open(dir.resolve("s.jsonl"));
        loop(session, provider(new Usage(12, 3, -1, -1))).runOnce("你好", null);

        assertEquals(1, session.usages().size(), "真实一轮应落 1 条 usage 记录");
        UsageRecord record = session.usages().get(0);
        assertTrue(record.measured(), "供应商回了 usage 应记实测");
        assertEquals(12, record.inputTokens());
        assertEquals(3, record.outputTokens());
        assertEquals(-1, record.cacheReadTokens(), "未回的缓存字段应保持未知(-1)");
        assertEquals("test-provider", record.providerId());
        assertEquals("test-model", record.modelId());

        List<String> lines = Files.readAllLines(session.transcriptFile());
        assertTrue(lines.get(lines.size() - 1).contains("\"type\":\"usage\""),
                "usage 行应跟在 assistant 消息之后，实际: " + lines);
        assertTrue(lines.get(lines.size() - 2).contains("\"role\":\"assistant\""),
                "usage 行前一行应是 assistant 消息，实际: " + lines);
    }

    @Test
    void unknownUsageFallsBackToEstimatedAndStillPersists() throws Exception {
        Session session = Session.open(dir.resolve("s.jsonl"));
        loop(session, provider(Usage.UNKNOWN)).runOnce("你好", null);

        assertEquals(1, session.usages().size(), "估算轮也必须落 usage 记录");
        UsageRecord record = session.usages().get(0);
        assertFalse(record.measured(), "供应商未回 usage 应记估算而非实测");
        assertNotEquals(-1, record.inputTokens(), "估算输入应给出非负估值");
        assertTrue(record.outputTokens() >= 0, "估算输出应给出非负估值");
        assertEquals(-1, record.cacheReadTokens());
        assertTrue(Files.readAllLines(session.transcriptFile()).stream()
                        .anyMatch(line -> line.contains("\"type\":\"usage\"")),
                "转写里必须有 type=usage 行");
    }
}
