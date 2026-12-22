package dev.jclaudecode.loop;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jclaudecode.TestPromptTrust;
import dev.jclaudecode.TestProvider;
import dev.jclaudecode.llm.AssistantTurn;
import dev.jclaudecode.llm.ChatProvider;
import dev.jclaudecode.llm.TurnRequest;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.ReadTool;
import dev.jclaudecode.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 子目录约定按需注入(notes/366,阶段十 G55):Read 触达子目录文件后,
 * 该目录链上的 JCC.md 进入下一轮 system 动态段;同一约定不重复注入;
 * cwd 根的 JCC.md 属于启动段职责,按需段不重复管。
 */
class AgentLoopConventionTest {

    /** 第一轮要求 Read 子目录文件,第二轮收尾;记录每轮主请求的 system。 */
    static final class ReadThenReplyProvider extends TestProvider {
        final List<String> systems = new ArrayList<>();

        ReadThenReplyProvider() {
            super(false);
        }

        @Override
        public AssistantTurn stream(TurnRequest request, ChatProvider.Listener listener)
                throws java.io.IOException {
            if (request.tools().isEmpty()) {
                return super.stream(request, listener);
            }
            systems.add(request.system());
            if (systems.size() == 1) {
                ObjectNode input = JsonNodeFactory.instance.objectNode()
                        .put("file_path", "src/main/App.java");
                return new AssistantTurn(
                        List.of(new ContentBlock.ToolUse("call_read", "Read", input)),
                        "tool_use");
            }
            return new AssistantTurn(List.of(new ContentBlock.Text("已读")), "end_turn");
        }
    }

    @Test
    void readInSubdirectoryInjectsItsConventionIntoNextTurn(@TempDir Path dir) throws Exception {
        Path sub = dir.resolve("src").resolve("main");
        Files.createDirectories(sub);
        Files.writeString(sub.resolve("JCC.md"), "本目录约定: 一律使用 final");
        Files.writeString(sub.resolve("App.java"), "class App {}");
        // cwd 根也有约定:它属于启动段,不因 Read 触达而再次注入
        Files.writeString(dir.resolve("JCC.md"), "项目根约定");

        ToolRegistry registry = new ToolRegistry();
        registry.register(new ReadTool());
        Session session = Session.open(dir.resolve("s.jsonl"));
        ReadThenReplyProvider provider = new ReadThenReplyProvider();
        AgentLoop loop = new AgentLoop(provider, registry, PermissionGate.defaults(),
                Approver.alwaysAllow(), session, dir, null,
                AgentLoop.DEFAULT_MAX_TOKENS, AgentLoop.DEFAULT_MAX_TURNS);

        Path trustFile = dir.resolve("test-trust.json");
        String previousTrust = TestPromptTrust.install(trustFile);
        TestPromptTrust.trust(dir, trustFile);
        try {
            loop.runOnce("读一下 src/main/App.java", delta -> {
            });
        } finally {
            TestPromptTrust.restore(previousTrust);
        }


        assertEquals(2, provider.systems.size(), "两轮主请求都要有 system");
        String first = provider.systems.get(0);
        String second = provider.systems.get(1);
        assertFalse(second.equals(first), "第二轮 system 必须发生变化(注入约定)");

        // cwd 根约定属启动段职责(由 Cli.assembledSystemPrompt 装配,ProjectContextTest 覆盖):
        // 本测试传裸 systemPrompt,按需段不得越权注入 cwd 根
        assertEquals(0, countOccurrences(first, "项目根约定"));
        assertEquals(0, countOccurrences(second, "项目根约定"), "项目根约定不因 Read 触达而按需注入");

        // 子目录约定出现在第二轮(动态段)
        assertTrue(second.contains("本目录约定: 一律使用 final"), "子目录 JCC.md 应注入下一轮 system");
        assertFalse(first.contains("本目录约定"), "第一轮(触达前)不应提前注入");

        // 第二轮只注入一次
        assertEquals(1, countOccurrences(second, "本目录约定: 一律使用 final"));
    }

    private static int countOccurrences(String haystack, String needle) {
        int count = 0;
        int index = 0;
        while ((index = haystack.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }
}
