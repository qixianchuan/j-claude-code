package dev.jclaudecode.loop;

import dev.jclaudecode.TestProvider;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.ReadTool;
import dev.jclaudecode.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AgentLoop 测试:消息规范化、文本拼接、自动压缩触发(FR-07b)。 */
class AgentLoopTest {

    @Test
    void normalizeMergesAdjacentSameRoleMessages() {
        List<Message> messages = List.of(
                Message.userText("u1"),
                Message.assistant(List.of(new ContentBlock.Text("a1"))),
                Message.userText("u2"),
                Message.userText("u3"));

        List<Message> normalized = AgentLoop.normalizeMessages(messages);
        assertEquals(3, normalized.size(), "u2/u3 应合并为一条 user 消息");
        assertEquals("user", normalized.get(0).role().apiName());
        assertEquals("assistant", normalized.get(1).role().apiName());
        assertEquals("user", normalized.get(2).role().apiName());
        assertEquals(2, normalized.get(2).content().size());
    }

    @Test
    void normalizeDropsEmptyMessages() {
        List<Message> messages = List.of(
                Message.userText("keep"),
                new Message(dev.jclaudecode.model.Role.USER, List.of()));
        List<Message> normalized = AgentLoop.normalizeMessages(messages);
        assertEquals(1, normalized.size());
    }

    @Test
    void textOfConcatenatesOnlyTextBlocks() {
        List<ContentBlock> blocks = List.of(
                new ContentBlock.Text("你好"),
                new ContentBlock.Text("世界"));
        assertEquals("你好世界", AgentLoop.textOf(blocks));
    }

    // ---- 自动压缩集成(FR-07b,notes/12)----

    private record LoopFixture(AgentLoop loop, Session session) {
    }

    /** 构造超阈值会话(早期消息 ~300 tokens >> 有效窗口 80)+ 测试构造器 AgentLoop。 */
    private static LoopFixture fixture(TestProvider provider, int keepTokens, Path dir) throws Exception {
        Session session = Session.open(dir.resolve("s.jsonl"));
        for (int i = 0; i < 5; i++) {
            session.add(Message.userText("早期历史消息,内容较长,用来抬高 token 估算。" + "x".repeat(200) + i));
        }
        ToolRegistry registry = new ToolRegistry();
        registry.register(new ReadTool()); // 让主请求带工具定义,与"总结调用 tools=[]"可区分
        AgentLoop loop = new AgentLoop(
                provider, registry, PermissionGate.defaults(), Approver.alwaysDeny(),
                session, dir, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS, ToolObserver.noop(),
                100,          // contextLimit
                20,           // buffer → 有效窗口 80
                keepTokens,   // 尾段预算
                4096);        // 总结输出上限
        return new LoopFixture(loop, session);
    }

    @Test
    void runOnceAutoCompactsWhenOverThreshold(@TempDir Path dir) throws Exception {
        TestProvider provider = new TestProvider(false);
        LoopFixture fx = fixture(provider, 50, dir);

        AgentLoop.TurnResult result = fx.loop().runOnce("继续", delta -> {
        });

        assertEquals("end_turn", result.stopReason());
        assertEquals(1, fx.session().compactions().size(), "超窗应触发一次全量压缩");
        assertTrue(fx.session().messages().size() < 6, "压缩后消息应变少");
        assertTrue(provider.summaryCalls >= 1, "应发生一次总结调用");
        assertNotNull(provider.lastMainRequest);
        assertNotNull(provider.lastMainRequest.system(), "摘要应前置到 system");
        assertTrue(provider.lastMainRequest.system().contains("早期上下文摘要"));
    }

    @Test
    void runOnceSkipsAutoCompactGracefullyOnProviderFailure(@TempDir Path dir) throws Exception {
        TestProvider provider = new TestProvider(true); // 总结调用抛异常 → 跳过压缩
        LoopFixture fx = fixture(provider, 50, dir);

        AgentLoop.TurnResult result = fx.loop().runOnce("继续", delta -> {
        });

        assertEquals("end_turn", result.stopReason());
        assertEquals(0, fx.session().compactions().size(), "失败应跳过压缩,不崩");
        assertEquals(7, fx.session().messages().size(), "会话保持原样:5 历史 + 1 用户 + 1 助手回复");
        assertTrue(provider.mainCalls >= 1, "主对话仍正常进行");
    }
}