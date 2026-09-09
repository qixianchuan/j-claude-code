package dev.jclaudecode.loop;

import dev.jclaudecode.tool.ToolRegistry;
import dev.jclaudecode.tool.ToolSearchTool;
import dev.jclaudecode.tool.BashTool;
import dev.jclaudecode.tool.ReadTool;
import dev.jclaudecode.tool.EditTool;
import dev.jclaudecode.tool.WriteTool;
import dev.jclaudecode.tool.GlobTool;
import dev.jclaudecode.tool.GrepTool;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.llm.ChatProvider;
import dev.jclaudecode.llm.AssistantTurn;
import dev.jclaudecode.llm.ProviderInfo;
import dev.jclaudecode.llm.TurnRequest;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.tool.ToolSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AgentLoopResolveToolsTest {

    @TempDir
    Path tmpDir;

    @Test
    void belowThresholdReturnsAll() throws Exception {
        ToolRegistry reg = new ToolRegistry();
        reg.register(new BashTool());
        reg.register(new ReadTool());
        reg.register(new EditTool());
        reg.register(new WriteTool());
        reg.register(new GlobTool());
        reg.register(new GrepTool());
        reg.register(new ToolSearchTool(reg));
        AgentLoop loop = buildLoop(reg);
        List<ToolSpec> result = loop.resolveTools();
        assertEquals(7, result.size(), "7 built-in < 50 → full");
    }

    @Test
    void aboveThresholdKeepsOnlyCore() throws Exception {
        ToolRegistry reg = new ToolRegistry();
        reg.register(new BashTool());
        reg.register(new ReadTool());
        reg.register(new EditTool());
        reg.register(new WriteTool());
        reg.register(new GlobTool());
        reg.register(new GrepTool());
        reg.register(new ToolSearchTool(reg));
        for (int i = 0; i < 50; i++) {
            reg.register(new FakeTool("FakeTool_" + i));
        }
        AgentLoop loop = buildLoop(reg);
        List<ToolSpec> result = loop.resolveTools();
        assertEquals(7, result.size(), ">50 → only 7 core tools");
    }

    @Test
    void cacheHitsUntilRegistryVersionChanges() throws Exception {
        // notes/205 D2(round 268):版本一致 → 同一引用(缓存命中);注册新工具 → 失效重算
        ToolRegistry reg = new ToolRegistry();
        reg.register(new BashTool());
        reg.register(new ReadTool());
        AgentLoop loop = buildLoop(reg);

        List<ToolSpec> first = loop.resolveTools();
        List<ToolSpec> second = loop.resolveTools();
        assertSame(first, second, "版本未变应命中缓存(同一引用)");

        reg.register(new GrepTool());
        List<ToolSpec> third = loop.resolveTools();
        assertNotSame(first, third, "注册后版本变化应重算");
        assertEquals(3, third.size(), "新工具应出现在重算结果里");
    }

    private AgentLoop buildLoop(ToolRegistry reg) throws Exception {
        Session session = Session.create(tmpDir.resolve("s.jsonl"));
        return new AgentLoop(
                new FakeProvider(), reg, PermissionGate.defaults(),
                Approver.alwaysDeny(), session, tmpDir,
                null, 4096, 20, ToolObserver.noop(),
                200_000, 20_000, 8_000, 4096);
    }

    private record FakeProvider() implements ChatProvider {
        public ProviderInfo info() { return new ProviderInfo("test", "test", "test"); }
        public AssistantTurn stream(TurnRequest r, ChatProvider.Listener l) {
            return new AssistantTurn(List.of(new ContentBlock.Text("ok")), "end_turn");
        }
    }

    private record FakeTool(String name) implements dev.jclaudecode.tool.Tool {
        public ToolSpec spec() {
            return new ToolSpec(name, "fake", new com.fasterxml.jackson.databind.node.ObjectNode(
                    com.fasterxml.jackson.databind.node.JsonNodeFactory.instance), false, false);
        }
        public dev.jclaudecode.tool.ToolResult invoke(dev.jclaudecode.tool.ToolContext ctx,
                                                       com.fasterxml.jackson.databind.JsonNode input) {
            return dev.jclaudecode.tool.ToolResult.of("fake");
        }
    }
}
