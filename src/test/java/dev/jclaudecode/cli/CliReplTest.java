package dev.jclaudecode.cli;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jclaudecode.llm.AssistantTurn;
import dev.jclaudecode.llm.ChatProvider;
import dev.jclaudecode.llm.ProviderInfo;
import dev.jclaudecode.llm.TurnRequest;
import dev.jclaudecode.loop.AgentLoop;
import dev.jclaudecode.loop.Approver;
import dev.jclaudecode.loop.ToolObserver;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.ToolRegistry;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Cli headless/runRepl 可注入路径测试(notes/33):headless 用脚本化 provider 驱动
 * AgentLoop;runRepl 注入 BufferedReader/PrintStream 覆盖循环体与斜杠命令分支。
 */
class CliReplTest {

    /** 脚本化 provider:返回 end_turn,不调工具,便于 headless 全链路。 */
    private static ChatProvider endTurnProvider() {
        return new ChatProvider() {
            @Override
            public AssistantTurn stream(TurnRequest request, ChatProvider.Listener listener) {
                return new AssistantTurn(List.of(
                        new dev.jclaudecode.model.ContentBlock.Text("最终答复")), "end_turn");
            }

            @Override
            public ProviderInfo info() {
                return new ProviderInfo("test", "Test", "m");
            }
        };
    }

    private AgentLoop loop() throws Exception {
        Path dir = Files.createTempDirectory("jcc-repl");
        Session session = Session.create(dir);
        ToolRegistry tools = Cli.defaultTools();
        PermissionGate gate = PermissionGate.defaults();
        return Cli.newLoop(endTurnProvider(), tools, gate, Approver.alwaysDeny(),
                session, dir, ToolObserver.noop(), "system");
    }

    @Test
    void headlessRunsOnceAndOutputsJson() throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        PrintStream originalOut = System.out;
        try {
            System.setOut(new PrintStream(bos, true, StandardCharsets.UTF_8));
            int code = Cli.headless(loop(), "帮我看看这个项目");
            assertEquals(0, code, "end_turn 正常结束应返回 0");
        } finally {
            System.setOut(originalOut);
        }
        String json = bos.toString(StandardCharsets.UTF_8);
        assertTrue(json.contains("\"stopReason\":\"end_turn\""), "JSON 应含停因:" + json);
        assertTrue(json.contains("最终答复"), "JSON 应含最终答复:" + json);
    }

    @Test
    void runReplExitsOnQuitCommand() throws Exception {
        Path dir = Files.createTempDirectory("jcc-repl");
        Session session = Session.create(dir);
        ToolRegistry tools = Cli.defaultTools();
        PermissionGate gate = PermissionGate.defaults();
        BufferedReader reader = new BufferedReader(new StringReader("hello\n/exit\n"));
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bos, true, StandardCharsets.UTF_8);
        Approver approver = Cli.approverFor(false, reader);

        int code = Cli.runRepl(endTurnProvider(), tools, gate, approver, session, dir,
                ToolObserver.noop(), "system", reader, out, false, false);
        assertEquals(0, code, "用户输入 /exit 应正常退出");
        String text = bos.toString(StandardCharsets.UTF_8);
        assertTrue(text.contains("你>"), "应有输入提示:" + text);
    }

    /** 空输入友好提示(notes/108 D1,R71):空行应提示"请输入任务描述"。 */
    @Test
    void runReplEmptyInputShowsPrompt() throws Exception {
        Path dir = Files.createTempDirectory("jcc-repl");
        Session session = Session.create(dir);
        ToolRegistry tools = Cli.defaultTools();
        PermissionGate gate = PermissionGate.defaults();
        // 首行空行(仅回车)应触发空输入提示,然后 /exit 退出
        BufferedReader reader = new BufferedReader(new StringReader("\n/exit\n"));
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bos, true, StandardCharsets.UTF_8);
        Approver approver = Cli.approverFor(false, reader);

        int code = Cli.runRepl(endTurnProvider(), tools, gate, approver, session, dir,
                ToolObserver.noop(), "system", reader, out, false, false);
        assertEquals(0, code);
        String text = bos.toString(StandardCharsets.UTF_8);
        assertTrue(text.contains("请输入任务描述"), "空输入应提示任务描述:" + text);
    }

    @Test
    void runReplHandlesCompactCommand() throws Exception {
        Path dir = Files.createTempDirectory("jcc-repl");
        Session session = Session.create(dir);
        ToolRegistry tools = Cli.defaultTools();
        PermissionGate gate = PermissionGate.defaults();
        // /compact 触发 fullCompactNow(消息太少 → 返回 null → 提示无需压缩)
        BufferedReader reader = new BufferedReader(new StringReader("/compact\nquit\n"));
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bos, true, StandardCharsets.UTF_8);
        Approver approver = Cli.approverFor(false, reader);

        int code = Cli.runRepl(endTurnProvider(), tools, gate, approver, session, dir,
                ToolObserver.noop(), "system", reader, out, false, false);
        assertEquals(0, code);
        String text = bos.toString(StandardCharsets.UTF_8);
        assertTrue(text.contains("无需压缩") || text.contains("继续对话"),
                "消息太少时 /compact 应提示无需压缩:" + text);
    }

    @Test
    void runReplNullLineBreaksLoop() throws Exception {
        Path dir = Files.createTempDirectory("jcc-repl");
        Session session = Session.create(dir);
        ToolRegistry tools = Cli.defaultTools();
        PermissionGate gate = PermissionGate.defaults();
        // StringReader 读到末尾返回 -1 → readLine 返回 null → 循环 break
        BufferedReader reader = new BufferedReader(new StringReader(""));
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bos, true, StandardCharsets.UTF_8);
        Approver approver = Cli.approverFor(false, reader);

        int code = Cli.runRepl(endTurnProvider(), tools, gate, approver, session, dir,
                ToolObserver.noop(), "system", reader, out, false, false);
        assertEquals(0, code);
    }

    @Test
    void runReplPlainTextFallsThroughToLoop() throws Exception {
        Path dir = Files.createTempDirectory("jcc-repl");
        Session session = Session.create(dir);
        ToolRegistry tools = Cli.defaultTools();
        PermissionGate gate = PermissionGate.defaults();
        // 非斜杠命令(普通文本)→ runOnce;end_turn provider 一轮结束
        BufferedReader reader = new BufferedReader(new StringReader("帮我看看\nquit\n"));
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bos, true, StandardCharsets.UTF_8);
        Approver approver = Cli.approverFor(false, reader);

        int code = Cli.runRepl(endTurnProvider(), tools, gate, approver, session, dir,
                ToolObserver.noop(), "system", reader, out, false, false);
        assertEquals(0, code);
        String text = bos.toString(StandardCharsets.UTF_8);
        assertTrue(text.contains("┌─") && text.contains("模型: m"),
                "普通输入应走 runOnce 并回显 assistant 头部与状态行:" + text);
    }

    @Test
    void runReplUnknownSlashIsRejectedWithoutModelCall() throws Exception {
        Path dir = Files.createTempDirectory("jcc-repl");
        Session session = Session.create(dir);
        ToolRegistry tools = Cli.defaultTools();
        PermissionGate gate = PermissionGate.defaults();
        dev.jclaudecode.TestProvider provider = new dev.jclaudecode.TestProvider(false);
        // /nope 应被拦下;/quit 应作为 /exit 别名直接退出,不能再报一次未知命令
        BufferedReader reader = new BufferedReader(new StringReader("/nope\n/quit\n"));
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bos, true, StandardCharsets.UTF_8);
        Approver approver = Cli.approverFor(false, reader);

        int code = Cli.runRepl(provider, tools, gate, approver, session, dir,
                ToolObserver.noop(), "system", reader, out, false, false);

        assertEquals(0, code);
        assertEquals(0, provider.mainCalls, "未知斜杠命令不得发给模型");
        String text = bos.toString(StandardCharsets.UTF_8);
        assertTrue(text.contains("[未知命令] /nope"),
                "REPL 应提示未知斜杠命令: " + text);
        assertFalse(text.contains("[未知命令] /quit"),
                "/quit 应作为 /exit 别名被识别: " + text);
    }

    @Test
    void runReplModelCommandPrintsCurrent() throws Exception {
        Path dir = Files.createTempDirectory("jcc-repl");
        Session session = Session.create(dir);
        ToolRegistry tools = Cli.defaultTools();
        PermissionGate gate = PermissionGate.defaults();
        // /model 无参 → 打印当前模型并返回原 provider
        BufferedReader reader = new BufferedReader(new StringReader("/model\nquit\n"));
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bos, true, StandardCharsets.UTF_8);
        Approver approver = Cli.approverFor(false, reader);

        int code = Cli.runRepl(endTurnProvider(), tools, gate, approver, session, dir,
                ToolObserver.noop(), "system", reader, out, false, false);
        assertEquals(0, code);
        String text = bos.toString(StandardCharsets.UTF_8);
        assertTrue(text.contains("当前模型: Test"), "应打印当前模型展示名:" + text);
        assertTrue(text.contains("tokens"), "/model 无参应输出 token 用量(notes/109 D1):" + text);
        assertTrue(text.matches("(?s).*\\d+\\.\\d% of \\d+.*"),
                "/model 无参应含百分比格式 %.1f%% of N(notes/141 D1): " + text);
        assertTrue(text.contains("可用模型"), "/model 无参应显示可用模型列表(notes/126 D1):" + text);
        assertTrue(text.contains("用法:"), "/model 无参应显示用法提示(notes/131 D1):" + text);
    }

    @Test
    void runReplPlanToggleAndApproval() throws Exception {
        Path dir = Files.createTempDirectory("jcc-repl");
        Session session = Session.create(dir);
        ToolRegistry tools = Cli.defaultTools();
        PermissionGate gate = PermissionGate.defaults();
        // planFeatures=true:先 /plan 开(plan+bypass 互斥,bypass=false 可开),再普通输入触发轮末审批
        BufferedReader reader = new BufferedReader(new StringReader("/plan\n帮我做个计划\nn\nquit\n"));
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bos, true, StandardCharsets.UTF_8);
        Approver approver = Cli.approverFor(false, reader);

        int code = Cli.runRepl(endTurnProvider(), tools, gate, approver, session, dir,
                ToolObserver.noop(), "system", reader, out, false, true);
        assertEquals(0, code);
        String text = bos.toString(StandardCharsets.UTF_8);
        assertTrue(text.contains("plan 模式开"), "应提示进入 plan 模式:" + text);
        assertTrue(text.contains("仍在 plan 模式"), "拒绝批准应留在 plan 模式:" + text);
    }

    /**
     * 第 20 批(11-01 复审 §5.5 遗留):REPL 逐命令不崩/不落未知兜底矩阵。
     *
     * <p>{@code SlashCommandParityTest} 只守命令名集合,不能证明每条命令在 REPL 分发链里
     * 被正确消费;本用例把规格里全部 28 主名 + /quit 别名各喂一次(带安全参数,避网),
     * 断言返回 0、无未检查异常、不出现「[未知命令]」且没有任何输入漏给模型。
     */
    @Test
    void runReplEverySpecSlashCommandIsHandledWithoutCrashOrUnknownFallback() throws Exception {
        Cli.providerFactoryForTest(name -> new dev.jclaudecode.TestProvider(false));
        try {
            for (String exitCommand : List.of("/exit", "/quit")) {
                Path dir = Files.createTempDirectory("jcc-repl-matrix");
                Session session = Session.create(dir);
                ToolRegistry tools = Cli.defaultTools();
                PermissionGate gate = PermissionGate.defaults();
                dev.jclaudecode.TestProvider provider = new dev.jclaudecode.TestProvider(false);
                String script = String.join("\n",
                        "/help", "/history", "/clear", "/compact", "/rewind", "/restore", "/diff",
                        "/export", "/usage", "/status", "/mode", "/plan", "/effort", "/model",
                        "/models fake-model", "/theme", "/init", "/doctor", "/todo", "/tasks",
                        "/goal", "/goal status", "/trust-hooks", "/trust-mcp", "/sessions",
                        "/cleanup", "/audit", "/mcp", exitCommand);
                BufferedReader reader = new BufferedReader(new StringReader(script + "\n"));
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                PrintStream out = new PrintStream(bos, true, StandardCharsets.UTF_8);
                Approver approver = Cli.approverFor(false, reader);

                int code = Cli.runRepl(provider, tools, gate, approver, session, dir,
                        ToolObserver.noop(), "system", reader, out, false, false);

                String text = bos.toString(StandardCharsets.UTF_8);
                assertEquals(0, code, "全部斜杠命令应正常执行并以 " + exitCommand + " 退出");
                assertEquals(0, provider.mainCalls, "斜杠命令不得漏给模型对话");
                assertFalse(text.contains("[未知命令]"),
                        "规格内命令不得落入未知命令兜底: " + text);
            }
        } finally {
            Cli.providerFactoryForTest(null);
        }
    }

    @Test
    void runReplPlanToggleBlockedByBypass() throws Exception {
        Path dir = Files.createTempDirectory("jcc-repl");
        Session session = Session.create(dir);
        ToolRegistry tools = Cli.defaultTools();
        PermissionGate gate = PermissionGate.defaults();
        gate.setBypassAll(true);
        // bypass 下开 plan 被拒(ADR-003 round 25 D6:plan 与 bypass 互斥)
        BufferedReader reader = new BufferedReader(new StringReader("/plan\nquit\n"));
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bos, true, StandardCharsets.UTF_8);
        Approver approver = Cli.approverFor(true, reader);

        int code = Cli.runRepl(endTurnProvider(), tools, gate, approver, session, dir,
                ToolObserver.noop(), "system", reader, out, false, true);
        assertEquals(0, code);
        String text = bos.toString(StandardCharsets.UTF_8);
        assertTrue(text.contains("不可用 plan 模式"), "bypass 下应拒绝 plan:" + text);
    }
}
