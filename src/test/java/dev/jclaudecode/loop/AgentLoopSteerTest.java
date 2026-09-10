package dev.jclaudecode.loop;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jclaudecode.TestProvider;
import dev.jclaudecode.llm.AssistantTurn;
import dev.jclaudecode.llm.ChatProvider;
import dev.jclaudecode.llm.TurnRequest;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import dev.jclaudecode.model.Role;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.Tool;
import dev.jclaudecode.tool.ToolContext;
import dev.jclaudecode.tool.ToolRegistry;
import dev.jclaudecode.tool.ToolSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 运行中插话 steer(notes/321,学自 soloncode-ref SteerInterceptor)。 */
class AgentLoopSteerTest {

    private record Fx(AgentLoop loop, Session session) {
    }

    private static Fx fixture(ChatProvider provider, Tool tool, Path dir) throws Exception {
        Session session = Session.open(dir.resolve("s.jsonl"));
        ToolRegistry registry = new ToolRegistry();
        if (tool != null) {
            registry.register(tool);
        }
        AgentLoop loop = new AgentLoop(
                provider, registry, PermissionGate.defaults(), Approver.alwaysAllow(),
                session, dir, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS);
        return new Fx(loop, session);
    }

    /** 假 Provider:第一次主调用返回 tool_use,之后返回纯文本;记录每次主请求。 */
    private static final class TwoPhaseProvider extends TestProvider {
        final List<TurnRequest> mainRequests = new java.util.ArrayList<>();

        TwoPhaseProvider() {
            super(false);
        }

        @Override
        public AssistantTurn stream(TurnRequest request, ChatProvider.Listener listener) throws java.io.IOException {
            if (request.tools().isEmpty()) {
                return super.stream(request, listener); // 摘要调用
            }
            mainRequests.add(request);
            if (mainRequests.size() == 1) {
                ObjectNode input = JsonNodeFactory.instance.objectNode();
                return new AssistantTurn(
                        List.of(new ContentBlock.ToolUse("call_1", "steer_probe", input)),
                        "tool_use");
            }
            return new AssistantTurn(
                    List.of(new ContentBlock.Text("第二轮答复")), "end_turn");
        }
    }

    private static boolean sessionHasText(Session session, String expected) {
        return session.messages().stream().anyMatch(m -> m.role() == Role.USER
                && m.content().stream().anyMatch(b -> b instanceof ContentBlock.Text t
                && t.text().equals(expected)));
    }

    private static boolean requestHasText(TurnRequest request, String expected) {
        return request.messages().stream().anyMatch(m -> m.role() == Role.USER
                && m.content().stream().anyMatch(b -> b instanceof ContentBlock.Text t
                && t.text().equals(expected)));
    }

    /** 静默探测工具:仅用于让请求带上工具定义(与摘要调用可区分),不产生插话。 */
    private static final class SilentProbeTool implements Tool {
        @Override
        public ToolSpec spec() {
            return new ToolSpec("steer_probe", "探测工具",
                    JsonNodeFactory.instance.objectNode(), true, false);
        }

        @Override
        public dev.jclaudecode.tool.ToolResult invoke(ToolContext ctx, JsonNode input) {
            return new dev.jclaudecode.tool.ToolResult("probe-ok");
        }
    }

    @Test
    void steerTextInjectsWithPrefixInSecondRound(@TempDir Path dir) throws Exception {
        TwoPhaseProvider provider = new TwoPhaseProvider();
        Fx fx = fixture(provider, new SilentProbeTool(), dir);
        // runOnce 前入箱:等效"首轮运行期间到达但首轮不注入"(守卫 1)
        fx.loop().steer("先看看测试文件");

        fx.loop().runOnce("帮我查一下", delta -> {
        });

        // 第一轮请求:只有原始 prompt,插话不得提前注入
        assertFalse(requestHasText(provider.mainRequests.get(0), AgentLoop.STEER_PREFIX + "先看看测试文件"),
                "首轮请求不得注入插话");
        // 第二轮请求:插话以带前缀的 user 消息注入
        assertTrue(requestHasText(provider.mainRequests.get(1), AgentLoop.STEER_PREFIX + "先看看测试文件"),
                "第二轮请求应注入带前缀的插话");
        // 注入消息已落盘(本项目口径:插话入会话持久化,与 soloncode-ref 的零持久化取舍不同)
        assertTrue(sessionHasText(fx.session(), AgentLoop.STEER_PREFIX + "先看看测试文件"));
        assertFalse(fx.loop().hasPendingSteers(), "注入后邮箱应清空");
    }

    @Test
    void steerSubmittedDuringToolExecutionInjects(@TempDir Path dir) throws Exception {
        TwoPhaseProvider provider = new TwoPhaseProvider();
        // 工具执行时提交插话:模拟用户在任务运行中输入。
        // AgentLoop 在工具调用前已构造完成,用 AtomicReference 把 loop 交给工具。
        AtomicReference<AgentLoop> loopRef = new AtomicReference<>();
        Tool probe = new Tool() {
            @Override
            public ToolSpec spec() {
                return new ToolSpec("steer_probe", "探测工具",
                        JsonNodeFactory.instance.objectNode(), true, false);
            }

            @Override
            public dev.jclaudecode.tool.ToolResult invoke(ToolContext ctx, JsonNode input) {
                loopRef.get().steer("运行中补充");
                return new dev.jclaudecode.tool.ToolResult("probe-ok");
            }
        };
        Fx fx = fixture(provider, probe, dir);
        loopRef.set(fx.loop());

        fx.loop().runOnce("开始任务", delta -> {
        });

        assertTrue(requestHasText(provider.mainRequests.get(1), AgentLoop.STEER_PREFIX + "运行中补充"),
                "工具执行期间提交的插话应在第二轮注入");
    }

    @Test
    void steerAtDirectAnswerExitIsQueuedNotLost(@TempDir Path dir) throws Exception {
        TestProvider provider = new TestProvider(false); // 直接答复,无工具轮
        Fx fx = fixture(provider, null, dir);
        fx.loop().steer("任务结束后才到达的插话");

        fx.loop().runOnce("你好", delta -> {
        });

        // 无悬挂兜底:出口残留插话转为普通用户消息落盘(不带前缀),随下一次请求发出
        assertTrue(sessionHasText(fx.session(), "任务结束后才到达的插话"),
                "出口残留插话应转为排队输入落盘,不得静默丢弃");
        assertFalse(fx.loop().hasPendingSteers());
    }

    @Test
    void steerValidation(@TempDir Path dir) throws Exception {
        TwoPhaseProvider provider = new TwoPhaseProvider();
        Fx fx = fixture(provider, null, dir);
        assertFalse(fx.loop().steer(null), "null 拒绝");
        assertFalse(fx.loop().steer("   "), "空白拒绝");
        assertTrue(fx.loop().steer("ok"));
        // 超长截断:入箱文本不超过上限
        assertTrue(fx.loop().steer("x".repeat(AgentLoop.MAX_STEER_TEXT_LENGTH + 100)));
        assertTrue(fx.loop().hasPendingSteers(), "验证用例未消费,邮箱应仍有残留");
    }
}
