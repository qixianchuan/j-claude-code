package dev.jclaudecode.loop;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jclaudecode.llm.AssistantTurn;
import dev.jclaudecode.llm.ChatProvider;
import dev.jclaudecode.llm.TurnRequest;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Role;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.Tool;
import dev.jclaudecode.tool.ToolContext;
import dev.jclaudecode.tool.ToolRegistry;
import dev.jclaudecode.tool.ToolResult;
import dev.jclaudecode.tool.ToolSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 审查 §4.5(round 512):observer 抛异常时同样不得炸掉回合。
 *
 * <p><b>回归背景</b>:{@code AgentLoop.invokeTool} 里的 {@code observer.onToolStart} 与
 * PreToolUse hook 原先在 try <b>之外</b>调用。回调一旦抛未检查异常就会穿透 invokeTool
 * 炸掉整轮,而 assistant(tool_use) 早已落盘却没有配对的 tool_result —— 下一次请求必 400
 * 且不可重试(会话永久卡死,与 notes/336、round 400 同源)。
 *
 * <p>修法:前置回调的失败也走"转成 {@code is_error} 的 tool_result"这条既有契约
 * —— 本方法 javadoc 写的就是"任何失败都不抛给调用方"。
 */
class AgentLoopObserverErrorTest {

    /** 一个正常返回的工具:用来证明失败来自前置回调而不是工具本身。 */
    private static final class OkTool implements Tool {

        @Override
        public ToolSpec spec() {
            ObjectNode properties = JsonNodeFactory.instance.objectNode();
            ObjectNode dummy = properties.putObject("dummy");
            dummy.put("type", "string");
            ObjectNode parameters = JsonNodeFactory.instance.objectNode();
            parameters.put("type", "object");
            parameters.set("properties", properties);
            return new ToolSpec("Ok", "正常返回(测试用)", parameters, true, false);
        }

        @Override
        public ToolResult invoke(ToolContext ctx, JsonNode input) {
            return new ToolResult("ok");
        }
    }

    /** 首轮调一次工具(此时 observer 会抛),次轮给收尾文本。 */
    private static final class ThenReplyProvider extends dev.jclaudecode.TestProvider {

        private int call;

        ThenReplyProvider() {
            super(false);
        }

        @Override
        public AssistantTurn stream(TurnRequest request, ChatProvider.Listener listener) {
            call++;
            if (call == 1) {
                return new AssistantTurn(
                        List.of(new ContentBlock.ToolUse("call_obs", "Ok",
                                JsonNodeFactory.instance.objectNode())),
                        "tool_use");
            }
            return new AssistantTurn(List.of(new ContentBlock.Text("已恢复")), "end_turn");
        }
    }

    @Test
    void observerThrowingBecomesErrorToolResultAndLoopContinues(@TempDir Path dir) throws Exception {
        ToolRegistry registry = new ToolRegistry();
        registry.register(new OkTool());
        Session session = Session.open(dir.resolve("s.jsonl"));
        // 注意 11 参构造:observer 是**最后一个**参数(10 参版默认 ToolObserver.noop())
        AgentLoop loop = new AgentLoop(new ThenReplyProvider(), registry,
                PermissionGate.defaults(), Approver.alwaysAllow(), session, dir, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS,
                new ToolObserver() {
                    @Override
                    public void onToolStart(String toolName, JsonNode input) {
                        throw new IllegalStateException("模拟观察者自身 bug");
                    }

                    @Override
                    public void onToolEnd(String toolName, String toolUseId, boolean success,
                            String resultPreview) {
                        // 收尾回调保持正常,确保失败只可能来自 onToolStart
                    }
                });

        AgentLoop.TurnResult result = assertDoesNotThrow(
                () -> loop.runOnce("试一下", delta -> {
                }),
                "observer 抛异常不应炸掉整个回合(否则留下孤儿 tool_use → 会话永久 400)");

        assertEquals("已恢复", result.finalText(), "循环应带着 is_error 结果继续跑到收尾");
        dev.jclaudecode.session.SessionSequenceAssert.assertLegal(session.messages(), "会话不变量");

        ContentBlock.ToolResult tr = session.messages().stream()
                .filter(m -> m.role() == Role.USER)
                .flatMap(m -> m.content().stream())
                .filter(b -> b instanceof ContentBlock.ToolResult)
                .map(b -> (ContentBlock.ToolResult) b)
                .findFirst()
                .orElseThrow(() -> new AssertionError("前置回调失败也必须转成 tool_result"));
        assertEquals("call_obs", tr.toolUseId());
        assertTrue(tr.isError(), "必须标 is_error");
        assertTrue(tr.content().contains("IllegalStateException"),
                "错误文案应含异常类型便于定位: " + tr.content());
    }

    /**
     * 审查批次 7 严重 1 回归:收尾回调抛异常<b>不得把已成功的工具调用改写成失败</b>。
     *
     * <p>与上一个用例的区别在于时机。上一个是"前置"回调(onToolStart)抛 —— 工具
     * 压根没跑,转成 is_error 是对的。这个是工具**已经成功返回**之后,onToolEnd 抛 ——
     * 旧实现的顺序把 observer 调用放在 {@code success = true} 之前,于是异常落进
     * catch(RuntimeException),把成功结果改写成 error 回给模型,并让 PostToolUse hook
     * 收到 success=false。模型据此重试会造成重复副作用,而这只是一次 TUI 绘制 bug。
     */
    @Test
    void observerThrowingInOnToolEndKeepsSuccessfulResult(@TempDir Path dir) throws Exception {
        ToolRegistry registry = new ToolRegistry();
        registry.register(new OkTool());
        Session session = Session.open(dir.resolve("s.jsonl"));
        AgentLoop loop = new AgentLoop(new ThenReplyProvider(), registry,
                PermissionGate.defaults(), Approver.alwaysAllow(), session, dir, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS,
                new ToolObserver() {
                    @Override
                    public void onToolStart(String toolName, JsonNode input) {
                    }

                    @Override
                    public void onToolEnd(String toolName, String toolUseId, boolean success,
                            String resultPreview) {
                        throw new IllegalStateException("模拟观察者渲染 bug");
                    }
                });

        AgentLoop.TurnResult result = assertDoesNotThrow(
                () -> loop.runOnce("试一下", delta -> {
                }),
                "收尾回调抛异常不应炸掉回合");

        assertEquals("已恢复", result.finalText(), "循环应正常继续跑到收尾");
        dev.jclaudecode.session.SessionSequenceAssert.assertLegal(session.messages(), "会话不变量");

        ContentBlock.ToolResult tr = session.messages().stream()
                .filter(m -> m.role() == Role.USER)
                .flatMap(m -> m.content().stream())
                .filter(b -> b instanceof ContentBlock.ToolResult)
                .map(b -> (ContentBlock.ToolResult) b)
                .findFirst()
                .orElseThrow(() -> new AssertionError("收尾回调失败也必须产出 tool_result"));
        assertEquals("call_obs", tr.toolUseId());
        org.junit.jupiter.api.Assertions.assertFalse(tr.isError(),
                "工具已成功返回,观察者 bug 不得把结果改写成 is_error(否则模型会重试并重复副作用)");
    }
}
