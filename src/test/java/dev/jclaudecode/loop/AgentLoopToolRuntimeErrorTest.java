package dev.jclaudecode.loop;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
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
import dev.jclaudecode.tool.ToolResult;
import dev.jclaudecode.tool.ToolSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 工具抛未检查异常时的兜底(round 400,外部 review P2)。
 *
 * <p><b>回归背景</b>:{@code AgentLoop.invokeTool} 只捕获 InterruptedException /
 * ToolException / IOException。工具实现(尤其是 MCP 包装工具、子代理工具)抛出的
 * {@code NullPointerException} / {@code IllegalStateException} 这类运行时异常会
 * <u>直接穿透</u>,炸掉整个回合。
 *
 * <p>危害不止"这一轮失败":assistant 消息已带 tool_use 落盘却没有配对的 tool_result,
 * 于是下一次请求必 400 且不可重试——会话永久卡死,正是 notes/336 修的那一类缺陷。
 * 与 IOException 同口径转成 is_error 结果,循环才能继续。
 */
class AgentLoopToolRuntimeErrorTest {

    /** 一个调用即抛运行时异常的工具:模拟 MCP 包装/子代理里的 NPE。 */
    private static final class ExplodingTool implements Tool {

        @Override
        public ToolSpec spec() {
            ObjectNode properties = JsonNodeFactory.instance.objectNode();
            ObjectNode dummy = properties.putObject("dummy");
            dummy.put("type", "string");
            ObjectNode parameters = JsonNodeFactory.instance.objectNode();
            parameters.put("type", "object");
            parameters.set("properties", properties);
            return new ToolSpec("Explode", "总是抛运行时异常(测试用)", parameters, true, false);
        }

        @Override
        public ToolResult invoke(ToolContext ctx, JsonNode input) {
            throw new NullPointerException("模拟工具内部 NPE");
        }
    }

    /** 先调爆炸工具,再给一句收尾文本(证明循环没有被异常打断)。 */
    private static final class ExplodeThenReplyProvider extends dev.jclaudecode.TestProvider {

        private int call;

        ExplodeThenReplyProvider() {
            super(false);
        }

        @Override
        public AssistantTurn stream(TurnRequest request, ChatProvider.Listener listener) {
            call++;
            if (call == 1) {
                return new AssistantTurn(
                        List.of(new ContentBlock.ToolUse("call_boom", "Explode",
                                JsonNodeFactory.instance.objectNode())),
                        "tool_use");
            }
            return new AssistantTurn(List.of(new ContentBlock.Text("已恢复")), "end_turn");
        }
    }

    private static void assertNoOrphanToolUse(List<Message> messages) {
        Set<String> open = new HashSet<>();
        List<String> unmatched = new ArrayList<>();
        for (Message m : messages) {
            if (m.role() == Role.ASSISTANT) {
                for (ContentBlock b : m.content()) {
                    if (b instanceof ContentBlock.ToolUse tu) {
                        open.add(tu.id());
                    }
                }
            } else if (m.role() == Role.USER) {
                for (ContentBlock b : m.content()) {
                    if (b instanceof ContentBlock.ToolResult tr) {
                        if (!open.remove(tr.toolUseId())) {
                            unmatched.add("结果无对应调用: " + tr.toolUseId());
                        }
                    }
                }
            }
        }
        for (String id : open) {
            unmatched.add("调用无对应结果: " + id);
        }
        assertTrue(unmatched.isEmpty(), "会话存在未配对的 tool_use/tool_result: " + unmatched);
    }

    @Test
    void runtimeExceptionBecomesErrorToolResultAndLoopContinues(@TempDir Path dir) throws Exception {
        ToolRegistry registry = new ToolRegistry();
        registry.register(new ExplodingTool());
        Session session = Session.open(dir.resolve("s.jsonl"));
        AgentLoop loop = new AgentLoop(new ExplodeThenReplyProvider(), registry,
                PermissionGate.defaults(), Approver.alwaysAllow(), session, dir, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS);

        AgentLoop.TurnResult result = assertDoesNotThrow(
                () -> loop.runOnce("炸一下", delta -> {
                }),
                "工具抛 RuntimeException 不应炸掉整个回合");

        assertEquals("已恢复", result.finalText(), "循环应带着 is_error 结果继续跑到收尾");
        assertNoOrphanToolUse(session.messages());

        ContentBlock.ToolResult tr = session.messages().stream()
                .filter(m -> m.role() == Role.USER)
                .flatMap(m -> m.content().stream())
                .filter(b -> b instanceof ContentBlock.ToolResult)
                .map(b -> (ContentBlock.ToolResult) b)
                .findFirst()
                .orElseThrow(() -> new AssertionError("运行时异常必须转成 tool_result,否则会话永久 400"));
        assertEquals("call_boom", tr.toolUseId());
        assertTrue(tr.isError(), "必须标 is_error");
        // 报错里要带上异常类型,否则模型只能看到一句"内部错误"无法自我纠正
        assertTrue(tr.content().contains("NullPointerException"),
                "错误文案应含异常类型便于定位: " + tr.content());
    }
}
