package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ToolSearch 工具测试(FR-18 / notes/30):名称/描述命中、大小写不敏感、
 * 无命中给全量清单、MCP 来源标注、只读放行。
 */
class ToolSearchToolTest {

    @TempDir
    Path dir;

    /** 带内置 Read + 假 MCP 工具(db_query)的注册表。 */
    private static ToolRegistry registry() {
        ToolRegistry registry = new ToolRegistry();
        registry.register(new ReadTool());
        ToolSearchTool tool = new ToolSearchTool(registry);
        registry.register(tool);
        // 模拟 MCP 工具:名称带 server 前缀(db_query 是官方 MCP 示例工具名)
        Tool fakeMcp = new FakeTool("db_query", "execute SQL queries against the connected database");
        registry.register(fakeMcp);
        return registry;
    }

    private ToolResult search(ToolRegistry registry, String query) throws Exception {
        ToolSearchTool tool = (ToolSearchTool) registry.get("ToolSearch");
        ToolContext ctx = new ToolContext(dir, new FileStateCache());
        JsonNode input = JsonNodeFactory.instance.objectNode().put("query", query);
        return tool.invoke(ctx, input);
    }

    @Test
    void nameMatchFound() throws Exception {
        String result = search(registry(), "db").content();
        assertTrue(result.contains("db_query"), "名称命中应列出 db_query");
        assertTrue(result.contains("[MCP db]"), "应标注 MCP server 来源");
    }

    @Test
    void descriptionMatchIsCaseInsensitive() throws Exception {
        String result = search(registry(), "SQL").content();
        assertTrue(result.contains("db_query"), "描述命中且大小写不敏感(SQL vs execute sql)");
    }

    @Test
    void builtinToolsAreListed() throws Exception {
        String result = search(registry(), "read").content();
        assertTrue(result.contains("Read"), "内置 Read 应按名称命中");
        assertTrue(result.contains("[内置]"), "内置来源标注");
    }

    @Test
    void noMatchReturnsFullInventory() throws Exception {
        String result = search(registry(), "nonexistent-thing-xyz").content();
        assertTrue(result.contains("未找到匹配"), "无命中应明说");
        assertTrue(result.contains("Read") && result.contains("db_query") && result.contains("ToolSearch"),
                "无命中应给全量工具清单");
    }

    @Test
    void emptyQueryReturnsInventory() throws Exception {
        String result = search(registry(), "   ").content();
        assertTrue(result.contains("query 不能为空"), "空 query 应提示用法");
        assertTrue(result.contains("可用工具"), "空 query 应给全量清单");
        assertFalse(result.contains("未找到匹配"), "不应走无命中分支");
    }

    /** 极简假工具(MCP server 形态:描述里带数据库能力)。 */
    private record FakeTool(String name, String description) implements Tool {
        @Override
        public ToolSpec spec() {
            return new ToolSpec(name, description,
                    JsonNodeFactory.instance.objectNode(), false, false);
        }

        @Override
        public ToolResult invoke(ToolContext ctx, JsonNode input) {
            return ToolResult.of("fake");
        }
    }
}
