package dev.jclaudecode.loop;

import dev.jclaudecode.llm.ChatProvider;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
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
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R502:工具相位的 ESC 取消(候选池 #1)。
 *
 * <p>此前 cancelCurrentTurn 只被 provider 流逐帧检查,工具执行阶段按 ESC 无效 ——
 * 长批工具期间只能干等。现在 executeBatch 在工具边界检查取消:串行写工具不打断
 * 执行中的调用(协作式),但不再发起新工具;剩余槽位回填取消说明(配对完整),
 * 本轮以 "cancelled" 收尾,已产出的结果保留落盘。
 */
class AgentLoopToolPhaseCancelTest {

    /** 捕获 loop 实例(工具先于 loop 构造,invoke 时才能反查)。 */
    final AtomicReference<AgentLoop> loopRef = new AtomicReference<>();
    boolean secondToolRan;

    private Tool serialTool(String name, Runnable action) {
        return new Tool() {
            @Override
            public ToolSpec spec() {
                return new ToolSpec(name, "测试串行工具 " + name,
                        com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode(),
                        false, false);
            }

            @Override
            public ToolResult invoke(ToolContext ctx, com.fasterxml.jackson.databind.JsonNode input) {
                if (action != null) {
                    action.run();
                }
                return ToolResult.of("ok-" + name);
            }
        };
    }

    /** 脚本化 provider:首轮发两个串行工具调用,第二轮收尾(取消路径下不应到达)。 */
    private static final class ScriptedToolProvider implements ChatProvider {
        final dev.jclaudecode.llm.ProviderInfo info =
                new dev.jclaudecode.llm.ProviderInfo("test", "test", "test-model");
        final List<ContentBlock> firstTurn = new java.util.ArrayList<>();
        int mainCalls;

        @Override
        public dev.jclaudecode.llm.ProviderInfo info() {
            return info;
        }

        @Override
        public dev.jclaudecode.llm.AssistantTurn stream(
                dev.jclaudecode.llm.TurnRequest request, dev.jclaudecode.llm.ChatProvider.Listener listener) {
            mainCalls++;
            if (mainCalls == 1) {
                return new dev.jclaudecode.llm.AssistantTurn(firstTurn, "tool_use");
            }
            return new dev.jclaudecode.llm.AssistantTurn(
                    List.of(new ContentBlock.Text("处理完成。")), "end_turn");
        }
    }

    @Test
    void escDuringSerialToolPhaseStopsBatchAndKeepsResults(@TempDir Path dir) throws Exception {
        Session session = Session.open(dir.resolve("s.jsonl"));
        session.add(Message.userText("做两步"));
        ToolRegistry registry = new ToolRegistry();
        registry.register(serialTool("StepOne", () -> loopRef.get().cancelCurrentTurn()));
        registry.register(serialTool("StepTwo", () -> secondToolRan = true));

        ScriptedToolProvider provider = new ScriptedToolProvider();
        provider.firstTurn.add(ContentBlock.ToolUse.withInput("t-1", "StepOne",
                com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode()));
        provider.firstTurn.add(ContentBlock.ToolUse.withInput("t-2", "StepTwo",
                com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode()));

        AgentLoop loop = new AgentLoop(
                provider, registry, PermissionGate.defaults(), Approver.alwaysAllow(),
                session, dir, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS, ToolObserver.noop(),
                200_000, 20_000, 8_000, 4096);
        loopRef.set(loop);

        AgentLoop.TurnResult result = loop.runOnce("做两步", delta -> {
        });

        // 停因与范围:cancelled 收尾;第二轮推理不发生(第二轮 end_turn 不可达)
        assertEquals("cancelled", result.stopReason(), "停因应记 cancelled: " + result.stopReason());
        assertEquals(1, provider.mainCalls, "取消后不得再发起新一轮推理");
        assertFalse(secondToolRan, "取消后不得再执行新工具");

        // 配对完整 + 已产出结果保留 + 未执行槽位带取消说明
        List<Message> messages = session.messages();
        Message last = messages.get(messages.size() - 1);
        List<ContentBlock> content = last.content();
        assertEquals(2, content.size(), "两个 tool_use 都必须有配对结果(否则下轮 400)");
        ContentBlock.ToolResult r1 = (ContentBlock.ToolResult) content.get(0);
        ContentBlock.ToolResult r2 = (ContentBlock.ToolResult) content.get(1);
        assertEquals("t-1", r1.toolUseId());
        assertEquals("t-2", r2.toolUseId());
        assertTrue(r1.content().contains("ok-StepOne"), "已执行工具的真实结果应保留: " + r1.content());
        assertTrue(r2.content().contains("已取消"), "未执行槽位应有取消说明: " + r2.content());
        assertFalse(r2.content().contains("ok-StepTwo"), "取消的工具不得产出真实结果");
        // 上面是针对配对的定点断言;这里再整体过一遍四条不变量,覆盖另外三条
        // (不得以 user 开头 / 结果必须有 tool_use / 一次回答不能有两个 user)。
        dev.jclaudecode.session.SessionSequenceAssert.assertLegal(messages,
                "ESC 打断串行工具阶段后,会话序列必须完整合法");
    }

    /**
     * R505:ESC 经 cancelCurrentTurn 投递中断到执行线程 —— 阻塞中的串行工具
     * (模拟 BashTool 的 waitFor: sleep 被打断后返回取消结果)被唤醒,
     * 边界检查停止后续工具,本轮以 cancelled 收尾,且中断标记被消费
     * (不污染测试主线程 —— 泄漏会让下一次 runOnce 被误判"用户中断")。
     */
    @Test
    void escInterruptsRunningSerialToolAndFinishesCancelled(@TempDir Path dir) throws Exception {
        Session session = Session.open(dir.resolve("s2.jsonl"));
        session.add(Message.userText("跑长命令"));
        ToolRegistry registry = new ToolRegistry();
        // 模拟 BashTool 的中断链路:sleep(可中断点)被打断 → **工具自己捕获**并返回取消结果
        // (与 R505 后的真实 BashTool 同形;若像旧版那样上抛,会走 invokeTool 的
        // "工具执行被中断"拦截路径,那是本测试要区分开的另一条分支)
        registry.register(new Tool() {
            @Override
            public ToolSpec spec() {
                return new ToolSpec("SlowBash", "模拟长命令",
                        com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode(),
                        false, false);
            }

            @Override
            public ToolResult invoke(ToolContext ctx, com.fasterxml.jackson.databind.JsonNode input) {
                try {
                    Thread.sleep(30_000);
                } catch (InterruptedException e) {
                    return ToolResult.of("命令已按 ESC 取消,进程树已终止");
                }
                return ToolResult.of("ok-slow");
            }
        });
        registry.register(serialTool("StepTwo", () -> secondToolRan = true));

        ScriptedToolProvider provider = new ScriptedToolProvider();
        provider.firstTurn.add(ContentBlock.ToolUse.withInput("t-1", "SlowBash",
                com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode()));
        provider.firstTurn.add(ContentBlock.ToolUse.withInput("t-2", "StepTwo",
                com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode()));

        AgentLoop loop = new AgentLoop(
                provider, registry, PermissionGate.defaults(), Approver.alwaysAllow(),
                session, dir, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS, ToolObserver.noop(),
                200_000, 20_000, 8_000, 4096);
        loopRef.set(loop);

        // 模拟 TUI 取消键:独立线程 300ms 后 ESC(此时 runOnce 正阻塞在 SlowBash 上)
        Thread esc = new Thread(() -> {
            try {
                Thread.sleep(300);
            } catch (InterruptedException ignored) {
            }
            loop.cancelCurrentTurn();
        });
        esc.start();

        AgentLoop.TurnResult result = loop.runOnce("跑长命令", delta -> {
        });
        esc.join(5_000);

        assertEquals("cancelled", result.stopReason(), "打断链路应走取消收尾: " + result.stopReason());
        assertEquals(1, provider.mainCalls, "取消后不得再发起新一轮推理");
        assertFalse(secondToolRan, "取消后不得再执行后续工具");
        assertFalse(Thread.currentThread().isInterrupted(),
                "取消路径必须消费中断标记,否则污染调用线程的后续 runOnce");
        List<Message> messages = session.messages();
        List<ContentBlock> content = messages.get(messages.size() - 1).content();
        ContentBlock.ToolResult r1 = (ContentBlock.ToolResult) content.get(0);
        ContentBlock.ToolResult r2 = (ContentBlock.ToolResult) content.get(1);
        assertTrue(r1.content().contains("取消") || r1.content().contains("ESC"),
                "被打断的工具应返回取消说明: " + r1.content());
        assertTrue(r2.content().contains("已取消"), "未执行槽位应有取消说明: " + r2.content());
        dev.jclaudecode.session.SessionSequenceAssert.assertLegal(messages,
                "ESC 打断阻塞中的串行工具后,会话序列必须完整合法");
    }

    /**
     * R548(P0):单批只有**一个不响应中断的串行写工具**时按 ESC —— 落盘必须依然成功,
     * 且中断标志不得残留到下一轮。
     *
     * <p><b>守的是什么</b>:取消的消费点原先是"下一个工具开始前"与"本批结束后的取消收尾"。
     * 一批只有一个串行工具时两者都执行不到,于是带着中断标志去 {@code session.add} ——
     * 而 {@code Session} 的 append 快路径用 {@code FileChannel},中断标志置位时连
     * {@code size()} 都抛 {@code ClosedByInterruptException}。后果不是"这一轮没停好",
     * 而是三条一起:①磁盘留下孤儿 {@code tool_use}(内存已写、磁盘未写);
     * ②中断标志残留,该线程此后每个 {@code runOnce} 都在入口抛"用户中断";
     * ③会话文件被写坏,{@code --resume} 也不可恢复。
     *
     * <p><b>为什么不能照抄旁边那条用例</b>:上一条用 {@code Thread.sleep} 模拟长命令,
     * 而 {@code sleep} 被中断时**自己会清除中断标志** —— 恰好只覆盖了"工具消费了标志"
     * 这一种形态。生产里绝大多数工具({@code Files.writeString}、纯 CPU 计算、
     * {@code Files.copy})既不响应中断也不消费标志,本条用忙等如实复现那一形态。
     */
    @Test
    void escDuringUninterruptibleSerialToolStillPersistsAndDoesNotPoisonNextTurn(@TempDir Path dir)
            throws Exception {
        Session session = Session.open(dir.resolve("s3.jsonl"));
        ToolRegistry registry = new ToolRegistry();
        // 关键:忙等,不 sleep —— 既不响应中断,也不消费中断标志
        registry.register(serialTool("StubbornWrite", () -> {
            long end = System.currentTimeMillis() + 900;
            long sink = 0;
            while (System.currentTimeMillis() < end) {
                sink += System.nanoTime() & 0xFF;
            }
            if (sink == Long.MIN_VALUE) {
                throw new IllegalStateException("unreachable");
            }
        }));

        ScriptedToolProvider provider = new ScriptedToolProvider();
        provider.firstTurn.add(ContentBlock.ToolUse.withInput("t-1", "StubbornWrite",
                com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode()));

        AgentLoop loop = new AgentLoop(
                provider, registry, PermissionGate.defaults(), Approver.alwaysAllow(),
                session, dir, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS, ToolObserver.noop(),
                200_000, 20_000, 8_000, 4096);

        // 模拟 TUI ESC:独立线程在工具执行期间投递取消
        Thread esc = new Thread(() -> {
            try {
                Thread.sleep(250);
            } catch (InterruptedException ignored) {
                return;
            }
            loop.cancelCurrentTurn();
        });
        esc.start();

        AgentLoop.TurnResult result = loop.runOnce("跑一个不可中断的写工具", delta -> {
        });
        esc.join(5_000);

        assertEquals("cancelled", result.stopReason(),
                "取消应正常收尾而不是抛异常: " + result.stopReason());

        // ① 内存与磁盘必须一致(磁盘不能少一条 tool_result)
        List<Message> messages = session.messages();
        assertEquals(3, messages.size(), "内存应为 user + assistant + tool_result");
        List<ContentBlock> resultBlocks = messages.get(2).content();
        assertEquals(1, resultBlocks.size());
        assertTrue(((ContentBlock.ToolResult) resultBlocks.get(0)).content().contains("ok-StubbornWrite"),
                "已完成的工具结果应保留");

        // ② 磁盘配对完整 —— 这条是原先被打坏的地方
        List<String> lines = java.nio.file.Files.readAllLines(session.transcriptFile());
        String disk = String.join("\n", lines);
        long uses = countOccurrences(disk, "\"type\":\"tool_use\"");
        long results = countOccurrences(disk, "\"type\":\"tool_result\"");
        assertEquals(uses, results,
                "磁盘上 tool_use 与 tool_result 必须一一配对(否则该会话永久 400)");
        assertEquals(1, results, "本轮的 tool_result 必须真的落盘,而不是只留在内存里");

        dev.jclaudecode.session.SessionSequenceAssert.assertLegal(messages,
                "不可中断工具被 ESC 取消后,会话序列必须完整合法");

        // ③ 中断标志不得残留 —— 残留会让下一个 runOnce 在入口直接抛"用户中断"
        assertFalse(Thread.currentThread().isInterrupted(),
                "取消路径必须消费中断标记,否则同一线程的下一轮会被误判成用户中断");

        AgentLoop.TurnResult second = loop.runOnce("再问一句", delta -> {
        });
        assertEquals("end_turn", second.stopReason(),
                "取消之后同一线程的下一轮必须能正常跑完,而不是立刻抛'用户中断'");
    }

    /** 不重叠计数(仅用于断言磁盘上的块出现次数)。 */
    private static long countOccurrences(String haystack, String needle) {
        long count = 0;
        int idx = 0;
        while ((idx = haystack.indexOf(needle, idx)) >= 0) {
            count++;
            idx += needle.length();
        }
        return count;
    }
}
