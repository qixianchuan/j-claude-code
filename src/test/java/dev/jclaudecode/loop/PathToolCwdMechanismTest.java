package dev.jclaudecode.loop;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jclaudecode.TestProvider;
import dev.jclaudecode.llm.AssistantTurn;
import dev.jclaudecode.llm.ChatProvider;
import dev.jclaudecode.llm.TurnRequest;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Role;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.EditTool;
import dev.jclaudecode.tool.GlobTool;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.ReadTool;
import dev.jclaudecode.tool.ToolRegistry;
import dev.jclaudecode.tool.ToolSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 挂账 1(P2)机制收口回归:区外路径的裁决必须在 preflight 拿到真实 insideCwd。
 *
 * <p><b>修复前</b>:{@code AgentLoop.preflightTool} 把 {@code gate.check} 的 insideCwd
 * 参数硬编码 true,后果 ——
 * <ul>
 *   <li>SANDBOX / plan 模式把"区外只读"当"区内只读"放行,只在 ReadTool 执行期
 *       动态询问里偶然被拒(plan)或被放行(沙箱,只要工具自己不检查);</li>
 *   <li>默认模式下区外读绕过 preflight,授权完全依赖 ReadTool 自己记得问 ——
 *       新增只读路径工具漏挂自检就是无声的越界读通道;</li>
 *   <li>区外 Glob/Grep/RepoMap 静默走到工具内部才被拒,用户全程不知情。</li>
 * </ul>
 *
 * <p><b>修复后</b>:preflight 统一计算事实,SANDBOX/plan 区外读 → DENIED(不弹问);
 * DEFAULT/ACCEPT_EDITS 区外读 → preflight 恰好询问一次,批准后 ReadTool 的动态询问
 * 复用一次性标记,不二次弹问;编辑工具维持"工具内部拒绝"(不制造"先问后必错"的假询问)。
 */
class PathToolCwdMechanismTest {

    private record Fixture(AgentLoop loop, Session session) {
    }

    /** 第一次调用发一个 tool_use,之后给收尾文本(与 AgentLoopToolRuntimeErrorTest 同形)。 */
    private static final class ToolThenReplyProvider extends TestProvider {

        private final String toolName;
        private final JsonNode input;
        private int calls;

        ToolThenReplyProvider(String toolName, JsonNode input) {
            super(false);
            this.toolName = toolName;
            this.input = input;
        }

        @Override
        public AssistantTurn stream(TurnRequest request, ChatProvider.Listener listener) {
            calls++;
            if (calls == 1) {
                return new AssistantTurn(
                        List.of(new ContentBlock.ToolUse("call_1", toolName, input)), "tool_use");
            }
            return new AssistantTurn(List.of(new ContentBlock.Text("收尾")), "end_turn");
        }
    }

    /** 记录询问次数、可固定批准/拒绝的 Approver。 */
    private static final class CountingApprover implements Approver {

        private final AtomicInteger asks = new AtomicInteger();
        private final boolean allow;

        CountingApprover(boolean allow) {
            this.allow = allow;
        }

        @Override
        public boolean confirm(ToolSpec spec, JsonNode input) {
            return allow;
        }

        @Override
        public PermissionChoice choose(ToolSpec spec, JsonNode input) {
            asks.incrementAndGet();
            return allow ? PermissionChoice.ALLOW_ONE : PermissionChoice.DENY;
        }

        int asks() {
            return asks.get();
        }
    }

    private static Fixture fixture(Path cwd, ToolRegistry registry, PermissionGate gate,
            Approver approver, TestProvider provider, Path sessionFile) throws Exception {
        Session session = Session.open(sessionFile);
        AgentLoop loop = new AgentLoop(provider, registry, gate, approver, session, cwd, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS);
        return new Fixture(loop, session);
    }

    private static ContentBlock.ToolResult toolResult(Session session) {
        return session.messages().stream()
                .filter(m -> m.role() == Role.USER)
                .flatMap(m -> m.content().stream())
                .filter(b -> b instanceof ContentBlock.ToolResult)
                .map(b -> (ContentBlock.ToolResult) b)
                .findFirst()
                .orElseThrow(() -> new AssertionError("应有一条 tool_result"));
    }

    private static ObjectNode readInput(Path file) {
        return JsonNodeFactory.instance.objectNode().put("file_path", file.toString());
    }

    /**
     * DEFAULT 模式区外读:preflight 恰好询问一次;批准后 ReadTool 的动态询问
     * 必须复用一次性标记,不得二次弹问。
     */
    @Test
    void outsideReadInDefaultAsksExactlyOnceAndReusesApproval(@TempDir Path tmp) throws Exception {
        Path cwd = Files.createDirectories(tmp.resolve("proj"));
        Path outside = tmp.resolve("secret.txt");
        Files.writeString(outside, "NEEDLE-CONTENT-7788");

        ToolRegistry registry = new ToolRegistry();
        registry.register(new ReadTool());
        CountingApprover approver = new CountingApprover(true);
        Fixture fx = fixture(cwd, registry, PermissionGate.defaults(), approver,
                new ToolThenReplyProvider("Read", readInput(outside)), tmp.resolve("s.jsonl"));

        fx.loop().runOnce("读一下", null);

        assertEquals(1, approver.asks(),
                "区外读应恰好询问一次(preflight);ReadTool 执行期询问须复用批准标记");
        ContentBlock.ToolResult tr = toolResult(fx.session());
        assertFalse(tr.isError(), "批准后应读取成功: " + tr.content());
        assertTrue(tr.content().contains("NEEDLE-CONTENT-7788"), "应读到区外文件内容");
    }

    /** DEFAULT 模式区外读:拒绝发生在 preflight,工具不得执行(文档不落内容)。 */
    @Test
    void outsideReadDeniedAtPreflight(@TempDir Path tmp) throws Exception {
        Path cwd = Files.createDirectories(tmp.resolve("proj"));
        Path outside = tmp.resolve("secret.txt");
        Files.writeString(outside, "NEEDLE-CONTENT-7788");

        ToolRegistry registry = new ToolRegistry();
        registry.register(new ReadTool());
        CountingApprover approver = new CountingApprover(false);
        Fixture fx = fixture(cwd, registry, PermissionGate.defaults(), approver,
                new ToolThenReplyProvider("Read", readInput(outside)), tmp.resolve("s.jsonl"));

        fx.loop().runOnce("读一下", null);

        assertEquals(1, approver.asks(), "拒绝也只在 preflight 问一次");
        ContentBlock.ToolResult tr = toolResult(fx.session());
        assertTrue(tr.isError());
        assertTrue(tr.content().contains("用户拒绝"), tr.content());
        assertFalse(tr.content().contains("NEEDLE-CONTENT-7788"), "被拒后内容不得回流");
    }

    /**
     * SANDBOX 模式区外读:策略层直接 DENIED —— 必须不弹问(询问被批准就放行了,
     * 沙箱就失去意义),且不再依赖 ReadTool 的执行期自检兜底。
     */
    @Test
    void sandboxOutsideReadIsDeniedWithoutAsking(@TempDir Path tmp) throws Exception {
        Path cwd = Files.createDirectories(tmp.resolve("proj"));
        Path outside = tmp.resolve("secret.txt");
        Files.writeString(outside, "NEEDLE-CONTENT-7788");

        PermissionGate gate = PermissionGate.defaults();
        gate.setMode(PermissionGate.Mode.SANDBOX);
        ToolRegistry registry = new ToolRegistry();
        registry.register(new ReadTool());
        CountingApprover approver = new CountingApprover(true); // 即便"会批准"也不该被问到
        Fixture fx = fixture(cwd, registry, gate, approver,
                new ToolThenReplyProvider("Read", readInput(outside)), tmp.resolve("s.jsonl"));

        fx.loop().runOnce("读一下", null);

        assertEquals(0, approver.asks(), "沙箱模式的区外读应在策略层直接拒绝,不进入交互");
        ContentBlock.ToolResult tr = toolResult(fx.session());
        assertTrue(tr.isError());
        assertTrue(tr.content().contains("权限拒绝"), tr.content());
        assertFalse(tr.content().contains("NEEDLE-CONTENT-7788"), "被拒后内容不得回流");
    }

    /** plan 模式区外读:同样策略层 DENIED,不弹问(修复前只靠执行期动态询问偶然拦住)。 */
    @Test
    void planOutsideReadIsDeniedWithoutAsking(@TempDir Path tmp) throws Exception {
        Path cwd = Files.createDirectories(tmp.resolve("proj"));
        Path outside = tmp.resolve("secret.txt");
        Files.writeString(outside, "NEEDLE-CONTENT-7788");

        PermissionGate gate = PermissionGate.defaults();
        gate.setPlanMode(true);
        ToolRegistry registry = new ToolRegistry();
        registry.register(new ReadTool());
        CountingApprover approver = new CountingApprover(true);
        Fixture fx = fixture(cwd, registry, gate, approver,
                new ToolThenReplyProvider("Read", readInput(outside)), tmp.resolve("s.jsonl"));

        fx.loop().runOnce("读一下", null);

        assertEquals(0, approver.asks(), "plan 模式的区外读应在策略层直接拒绝,不进入交互");
        ContentBlock.ToolResult tr = toolResult(fx.session());
        assertTrue(tr.isError());
        assertTrue(tr.content().contains("权限拒绝"), tr.content());
    }

    /** SANDBOX 模式区内读仍免确认免询问(防止收口过度收紧沙箱内的合法探索)。 */
    @Test
    void sandboxInsideReadStillAllowedWithoutAsking(@TempDir Path tmp) throws Exception {
        Path cwd = Files.createDirectories(tmp.resolve("proj"));
        Path inside = cwd.resolve("ok.txt");
        Files.writeString(inside, "INSIDE-CONTENT-9900");

        PermissionGate gate = PermissionGate.defaults();
        gate.setMode(PermissionGate.Mode.SANDBOX);
        ToolRegistry registry = new ToolRegistry();
        registry.register(new ReadTool());
        CountingApprover approver = new CountingApprover(true);
        Fixture fx = fixture(cwd, registry, gate, approver,
                new ToolThenReplyProvider("Read", readInput(inside)), tmp.resolve("s.jsonl"));

        fx.loop().runOnce("读一下", null);

        assertEquals(0, approver.asks(), "区内只读在沙箱下应直接放行");
        ContentBlock.ToolResult tr = toolResult(fx.session());
        assertFalse(tr.isError(), tr.content());
        assertTrue(tr.content().contains("INSIDE-CONTENT-9900"));
    }

    /** DEFAULT 模式区内读:一切如旧,零询问。 */
    @Test
    void defaultInsideReadAllowedWithoutAsking(@TempDir Path tmp) throws Exception {
        Path cwd = Files.createDirectories(tmp.resolve("proj"));
        Path inside = cwd.resolve("ok.txt");
        Files.writeString(inside, "INSIDE-CONTENT-9900");

        ToolRegistry registry = new ToolRegistry();
        registry.register(new ReadTool());
        CountingApprover approver = new CountingApprover(true);
        Fixture fx = fixture(cwd, registry, PermissionGate.defaults(), approver,
                new ToolThenReplyProvider("Read", readInput(inside)), tmp.resolve("s.jsonl"));

        fx.loop().runOnce("读一下", null);

        assertEquals(0, approver.asks());
        ContentBlock.ToolResult tr = toolResult(fx.session());
        assertFalse(tr.isError(), tr.content());
    }

    /**
     * ACCEPT_EDITS 模式区外读:仍要被询问一次(该模式只豁免编辑工具,不等于"免读区外")。
     */
    @Test
    void acceptEditsOutsideReadStillAsksOnce(@TempDir Path tmp) throws Exception {
        Path cwd = Files.createDirectories(tmp.resolve("proj"));
        Path outside = tmp.resolve("secret.txt");
        Files.writeString(outside, "NEEDLE-CONTENT-7788");

        PermissionGate gate = PermissionGate.defaults();
        gate.setMode(PermissionGate.Mode.ACCEPT_EDITS);
        ToolRegistry registry = new ToolRegistry();
        registry.register(new ReadTool());
        CountingApprover approver = new CountingApprover(true);
        Fixture fx = fixture(cwd, registry, gate, approver,
                new ToolThenReplyProvider("Read", readInput(outside)), tmp.resolve("s.jsonl"));

        fx.loop().runOnce("读一下", null);

        assertEquals(1, approver.asks(), "ACCEPT_EDITS 只豁免编辑,区外读仍须询问且只问一次");
        ContentBlock.ToolResult tr = toolResult(fx.session());
        assertFalse(tr.isError(), tr.content());
        assertTrue(tr.content().contains("NEEDLE-CONTENT-7788"));
    }

    /**
     * ACCEPT_EDITS 模式区外编辑:不得产生"先询问后必错"的假询问 ——
     * 拒绝方是 Edit 工具内部的 resolveInside(以可读错误回报),此模式下不问用户。
     */
    @Test
    void acceptEditsOutsideEditRejectedByToolWithoutFakeAsk(@TempDir Path tmp) throws Exception {
        Path cwd = Files.createDirectories(tmp.resolve("proj"));
        Path outside = tmp.resolve("outside.txt");
        Files.writeString(outside, "x");

        PermissionGate gate = PermissionGate.defaults();
        gate.setMode(PermissionGate.Mode.ACCEPT_EDITS);
        ToolRegistry registry = new ToolRegistry();
        registry.register(new EditTool());
        CountingApprover approver = new CountingApprover(true);
        ObjectNode input = JsonNodeFactory.instance.objectNode()
                .put("file_path", outside.toString())
                .put("old_string", "x")
                .put("new_string", "y");
        Fixture fx = fixture(cwd, registry, gate, approver,
                new ToolThenReplyProvider("Edit", input), tmp.resolve("s.jsonl"));

        fx.loop().runOnce("改一下", null);

        assertEquals(0, approver.asks(), "区外编辑的拒绝方是工具内部,不应弹假询问");
        ContentBlock.ToolResult tr = toolResult(fx.session());
        assertTrue(tr.isError());
        assertTrue(tr.content().contains("工作目录之外"), tr.content());
        assertEquals("x", Files.readString(outside), "区外文件不得被改动");
    }

    /**
     * DEFAULT 模式区外 Glob:收口后先询问再被工具拒绝。这是记入台账的取舍 ——
     * 修复前用户全程不知情(静默走到工具内部才拒);询问的意义是让用户看见越界探查。
     */
    @Test
    void defaultOutsideGlobAsksThenToolRejects(@TempDir Path tmp) throws Exception {
        Path cwd = Files.createDirectories(tmp.resolve("proj"));
        Path outsideDir = Files.createDirectories(tmp.resolve("outside-dir"));

        ToolRegistry registry = new ToolRegistry();
        registry.register(new GlobTool());
        CountingApprover approver = new CountingApprover(true);
        ObjectNode input = JsonNodeFactory.instance.objectNode()
                .put("pattern", "**")
                .put("path", outsideDir.toString());
        Fixture fx = fixture(cwd, registry, PermissionGate.defaults(), approver,
                new ToolThenReplyProvider("Glob", input), tmp.resolve("s.jsonl"));

        fx.loop().runOnce("找一下", null);

        assertEquals(1, approver.asks(), "区外 Glob 应在 preflight 询问(修复前静默走到工具内部才拒)");
        ContentBlock.ToolResult tr = toolResult(fx.session());
        assertTrue(tr.isError(), "拒绝方仍是工具的 resolveInside(询问-后-拒绝的既定取舍)");
        assertTrue(tr.content().contains("工作目录之外"), tr.content());
    }
}
