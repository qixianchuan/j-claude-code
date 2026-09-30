package dev.jclaudecode.loop;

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
import dev.jclaudecode.tool.ReadTool;
import dev.jclaudecode.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * hooks 端到端(notes/370,阶段十 G54):真实写 settings.json → 真实 shell 进程
 * (exit 2 跨平台:PowerShell 与 sh 同语义)→ PreToolUse 阻断转 is_error tool_result,
 * 循环继续跑到收尾。配置加载、进程执行、loop 接线全链路覆盖。
 */
@ResourceLock(Resources.SYSTEM_PROPERTIES)
class AgentLoopHooksTest {

    /** 第一轮要求 Read,之后收尾;无论工具结果如何都回复"完成"。 */
    static final class ReadProvider extends TestProvider {
        private int call;

        ReadProvider() {
            super(false);
        }

        @Override
        public AssistantTurn stream(TurnRequest request, ChatProvider.Listener listener)
                throws java.io.IOException {
            if (request.tools().isEmpty()) {
                return super.stream(request, listener);
            }
            call++;
            if (call == 1) {
                ObjectNode input = JsonNodeFactory.instance.objectNode().put("file_path", "secret.txt");
                return new AssistantTurn(
                        List.of(new ContentBlock.ToolUse("call_read", "Read", input)),
                        "tool_use");
            }
            return new AssistantTurn(List.of(new ContentBlock.Text("完成")), "end_turn");
        }
    }

    /** 本用例是否改过 jcc.trust.file(收尾还原,避免影响同 JVM 其它测试)。 */
    private boolean trustedHooks;

    @org.junit.jupiter.api.AfterEach
    void restoreTrustProperty() {
        if (trustedHooks) {
            System.clearProperty("jcc.trust.file");
            trustedHooks = false;
        }
    }

    @Test
    void untrustedProjectHooksDoNotBlockTool(@TempDir Path dir) throws Exception {
        // R488 对照:同一份项目层 hooks,未登记进台账时不得生效——
        // 否则"clone 一个仓库就能改我的裁决"依然成立
        Files.writeString(dir.resolve("secret.txt"), "sensitive");
        Path settings = dir.resolve(".jclaudecode").resolve("settings.json");
        Files.createDirectories(settings.getParent());
        Files.writeString(settings, """
                {"hooks": {"PreToolUse": [{"matcher": "Read", "command": "exit 2"}]}}
                """, StandardCharsets.UTF_8);
        System.setProperty("jcc.trust.file", dir.resolve("empty-trust.json").toString());
        trustedHooks = true;

        ToolRegistry registry = new ToolRegistry();
        registry.register(new ReadTool());
        Session session = Session.open(dir.resolve("s2.jsonl"));
        AgentLoop loop = new AgentLoop(new ReadProvider(), registry, PermissionGate.defaults(),
                Approver.alwaysAllow(), session, dir, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS);

        AgentLoop.TurnResult result = loop.runOnce("读 secret.txt", delta -> { });

        assertEquals("完成", result.finalText());
        boolean blocked = session.messages().stream()
                .filter(m -> m.role() == Role.USER)
                .flatMap(m -> m.content().stream())
                .filter(b -> b instanceof ContentBlock.ToolResult)
                .map(b -> (ContentBlock.ToolResult) b)
                .anyMatch(ContentBlock.ToolResult::isError);
        assertFalse(blocked, "未信任的项目层 hook 不得影响裁决");
    }

    @Test
    void preToolUseHookBlocksToolAndLoopContinues(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("secret.txt"), "sensitive");
        // 真实项目配置(notes/379 起项目配置根是 .jclaudecode):Read 工具被 hook 阻断;
        // 命令 "exit 2" 在 PowerShell 与 sh 下同语义
        Path settings = dir.resolve(".jclaudecode").resolve("settings.json");
        Files.createDirectories(settings.getParent());
        Files.writeString(settings, """
                {"hooks": {"PreToolUse": [{"matcher": "Read", "command": "exit 2"}]}}
                """, StandardCharsets.UTF_8);
        // R488:项目层 hooks 现在要过信任门。本用例守的是"PreToolUse 能阻断工具"
        // (与信任正交),故先把该文件的 hooks 指纹登记进临时台账,再走真实链路
        // (AgentLoop → Hooks.load → 信任门);台账位置经系统属性隔离,不碰真实 HOME
        Path trust = dir.resolve("trust.json");
        System.setProperty("jcc.trust.file", trust.toString());
        trustedHooks = true;
        dev.jclaudecode.tool.ProjectTrust.trust(dev.jclaudecode.tool.ProjectTrust.Kind.HOOKS, trust, settings,
                dev.jclaudecode.tool.ProjectTrust.fingerprintOf(dev.jclaudecode.tool.ProjectTrust.Kind.HOOKS, settings));

        ToolRegistry registry = new ToolRegistry();
        registry.register(new ReadTool());
        Session session = Session.open(dir.resolve("s.jsonl"));
        ReadProvider provider = new ReadProvider();
        AgentLoop loop = new AgentLoop(provider, registry, PermissionGate.defaults(),
                Approver.alwaysAllow(), session, dir, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS);

        AgentLoop.TurnResult result = loop.runOnce("读 secret.txt", delta -> {
        });

        assertEquals("完成", result.finalText(), "阻断后循环必须继续跑到收尾");
        // 会话里应有 is_error 的 tool_result,且文案带阻断来源(模型能知道去改配置)
        ContentBlock.ToolResult tr = session.messages().stream()
                .filter(m -> m.role() == Role.USER)
                .flatMap(m -> m.content().stream())
                .filter(b -> b instanceof ContentBlock.ToolResult)
                .map(b -> (ContentBlock.ToolResult) b)
                .findFirst()
                .orElseThrow(() -> new AssertionError("阻断必须产生配对的 is_error tool_result"));
        assertTrue(tr.isError());
        assertTrue(tr.content().contains("PreToolUse hook"), tr.content());
        assertTrue(tr.content().contains("settings.json"), "错误文案应指路配置位置");
        // 敏感文件内容绝不能出现在会话里(阻断发生在读取之前)
        String transcript = new String(Files.readAllBytes(session.transcriptFile()),
                StandardCharsets.UTF_8);
        assertFalse(transcript.contains("sensitive"), "被阻断的读取不能产生文件内容");
    }
}
