package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ToolRegistry 注册代数测试(notes/211 G30,round 275):
 * version() 是 resolveTools 会话级缓存(notes/205)的失效依据,直测防回归。
 */
class ToolRegistryVersionTest {

    @TempDir
    Path tmpDir;

    @Test
    void versionStartsAtZeroAndBumpsPerRegister() {
        ToolRegistry reg = new ToolRegistry();
        assertEquals(0L, reg.version(), "初始代数应为 0");

        reg.register(fakeTool("A"));
        assertEquals(1L, reg.version(), "首次 register 后应为 1");

        reg.register(fakeTool("B"));
        reg.register(fakeTool("C"));
        assertEquals(3L, reg.version(), "每次 register 都自增");

        // 同名覆盖也计一次注册(版本仍前进,缓存正确失效)
        reg.register(fakeTool("A"));
        assertEquals(4L, reg.version(), "同名覆盖也应使版本前进");
    }

    private Tool fakeTool(String name) {
        return new Tool() {
            public ToolSpec spec() {
                return new ToolSpec(name, "fake", JsonNodeFactory.instance.objectNode(), false, false);
            }
            public ToolResult invoke(ToolContext ctx, com.fasterxml.jackson.databind.JsonNode input) {
                return ToolResult.of("fake");
            }
        };
    }
}
