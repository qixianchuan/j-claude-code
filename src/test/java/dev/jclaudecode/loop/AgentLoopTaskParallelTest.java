package dev.jclaudecode.loop;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jclaudecode.TestProvider;
import dev.jclaudecode.llm.AssistantTurn;
import dev.jclaudecode.llm.ChatProvider;
import dev.jclaudecode.llm.TurnRequest;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.TaskTool;
import dev.jclaudecode.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 并行子代理(notes/324,轮4):同批多个 task 调用(readOnly)应经 executeBatch
 * 的虚拟线程池真正并行执行,互不阻塞。
 */
class AgentLoopTaskParallelTest {

    /** 第一轮返回两个 task 调用,第二轮结束。 */
    private static final class TwoTaskProvider extends TestProvider {
        final List<TurnRequest> mainRequests = new java.util.ArrayList<>();

        TwoTaskProvider() {
            super(false);
        }

        @Override
        public AssistantTurn stream(TurnRequest request, ChatProvider.Listener listener)
                throws java.io.IOException {
            if (request.tools().isEmpty()) {
                return super.stream(request, listener);
            }
            mainRequests.add(request);
            if (mainRequests.size() == 1) {
                // 注意:两个 ToolUse 必须各用独立 ObjectNode——共享节点会被第二次 put 覆盖
                ObjectNode inA = JsonNodeFactory.instance.objectNode().put("prompt", "任务A");
                ObjectNode inB = JsonNodeFactory.instance.objectNode().put("prompt", "任务B");
                return new AssistantTurn(List.of(
                        new ContentBlock.ToolUse("call_a", "task", inA),
                        new ContentBlock.ToolUse("call_b", "task", inB)),
                        "tool_use");
            }
            return new AssistantTurn(List.of(new ContentBlock.Text("汇总完成")), "end_turn");
        }
    }

    @Test
    void twoTaskCallsRunInParallel(@TempDir Path dir) throws Exception {
        TwoTaskProvider provider = new TwoTaskProvider();
        // 屏障:两个 runner 必须同时在跑才能通过;2s 超时兜底防死锁
        CyclicBarrier barrier = new CyclicBarrier(2);
        ConcurrentLinkedQueue<String> threads = new ConcurrentLinkedQueue<>();

        TaskTool task = new TaskTool((subagent, prompt) -> {
            threads.add(Thread.currentThread().getName());
            try {
                barrier.await(2, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new IllegalStateException("未能在时限内汇合:说明两个子任务没有并行执行", e);
            }
            return prompt + " 完成";
        });
        ToolRegistry registry = new ToolRegistry();
        registry.register(task);
        Session session = Session.open(dir.resolve("s.jsonl"));
        AgentLoop loop = new AgentLoop(provider, registry, PermissionGate.defaults(),
                Approver.alwaysAllow(), session, dir, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS);

        AgentLoop.TurnResult result = loop.runOnce("并行派发两个子任务", delta -> {
        });

        assertEquals("汇总完成", result.finalText());
        assertEquals(2, threads.size(), "两个子任务都应执行");
        assertTrue(threads.stream().distinct().count() >= 1, "线程名已记录");
        // 诊断:列出会话里全部 ToolResult 内容,便于失败时定位
        String dump = session.messages().stream()
                .flatMap(m -> m.content().stream())
                .filter(b -> b instanceof ContentBlock.ToolResult)
                .map(b -> "[" + ((ContentBlock.ToolResult) b).isError() + "] "
                        + ((ContentBlock.ToolResult) b).content())
                .reduce((a, b) -> a + " || " + b).orElse("(无 tool_result)");
        // 两个 tool_result 都回填主会话
        assertTrue(session.messages().stream().anyMatch(m -> m.role() == dev.jclaudecode.model.Role.USER
                && m.content().stream().anyMatch(b -> b instanceof ContentBlock.ToolResult tr
                && tr.content().equals("[explore] 任务A 完成"))),
                "实际 tool_result: " + dump);
        assertTrue(session.messages().stream().anyMatch(m -> m.role() == dev.jclaudecode.model.Role.USER
                && m.content().stream().anyMatch(b -> b instanceof ContentBlock.ToolResult tr
                && tr.content().equals("[explore] 任务B 完成"))));
    }
}
