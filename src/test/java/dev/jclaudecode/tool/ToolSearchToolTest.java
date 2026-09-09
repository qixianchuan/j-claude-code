package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
        assertTrue(result.contains("共") && result.contains("个工具可用"), "应显示工具总数(notes/51): " + result);
    }

    @Test
    void emptyQueryReturnsInventory() throws Exception {
        String result = search(registry(), "   ").content();
        assertTrue(result.contains("query 不能为空"), "空 query 应提示用法");
        assertTrue(result.contains("输入关键词搜索工具能力"), "空 query 应含用法提示(notes/89 R89): " + result);
        assertTrue(result.contains("可用工具"), "空 query 应给全量清单");
        assertTrue(result.contains("共") && result.contains("个工具可用"), "空查询应显示工具总数(notes/51): " + result);
        assertFalse(result.contains("未找到匹配"), "不应走无命中分支");
    }

    @Test
    void exactNameMatchRanksFirst() throws Exception {
        // 精确匹配 db_query 应排在名称包含和描述包含之前
        String result = search(registry(), "db_query").content();
        int exactPos = result.indexOf("db_query");
        assertTrue(exactPos >= 0, "精确匹配应命中 db_query");
        // 精确匹配是第一个工具名(排在最前)
        String firstLine = result.split("\n")[1];
        assertTrue(firstLine.contains("db_query"), "精确匹配应排第一行,实际: " + firstLine);
    }

    @Test
    void nameContainsRanksAboveDescriptionOnly() throws Exception {
        // "read" 同时命中内置 Read(名称包含)和 db_query 描述("read" in "execute SQL queries against the connected database" no)
        // 实际上 db_query 描述不含 "read",但 Bash 工具描述可能含;用 "Bash" 验证
        ToolRegistry reg = new ToolRegistry();
        reg.register(new ReadTool());
        reg.register(new BashTool());
        reg.register(new ToolSearchTool(reg));
        reg.register(new FakeTool("logger_tool", "read and parse application logs"));
        String result = search(reg, "read").content();
        // Read 应排在 logger_tool 之前(Read 是名称包含,logger_tool 是描述包含)
        int readPos = result.indexOf("- Read");
        int loggerPos = result.indexOf("- logger_tool");
        assertTrue(readPos >= 0 && loggerPos >= 0, "两者都应命中");
        assertTrue(readPos < loggerPos, "名称包含应排在描述包含之前: Read@%d vs logger@%d".formatted(readPos, loggerPos));
    }

    @Test
    void caseFoldingWorks() throws Exception {
        // 大小写不敏感: "SQL" 应命中 db_query 的描述 "execute SQL queries"
        String lower = search(registry(), "sql").content();
        String upper = search(registry(), "SQL").content();
        assertTrue(lower.contains("db_query"), "小写 sql 均应命中 db_query");
        assertTrue(upper.contains("db_query"), "大写 SQL 均应命中 db_query");
        // 反向:大写查询命中小写描述(notes/96 D1)
        String upperQuery = search(registry(), "DATABASE").content();
        assertTrue(upperQuery.contains("db_query"), "大写 DATABASE 应命中 db_query 小写描述");
        // 头部不同("匹配 sql" vs "匹配 SQL"),但工具列表应一致
        String lowerBody = lower.substring(lower.indexOf('\n'));
        String upperBody = upper.substring(upper.indexOf('\n'));
        assertEquals(lowerBody, upperBody, "大小写折叠后工具列表应一致");
    }

    /** 排序验证:精确名排在名称包含前;名称包含排在描述包含前(notes/77 D1)。 */
    @Test
    void searchRankingPrioritizesExactName() throws Exception {
        ToolRegistry reg = new ToolRegistry();
        // 描述包含 "git"
        reg.register(new FakeTool("logger_tool", "read and parse git commit logs"));
        // 名称包含 "git" 但非精确
        reg.register(new FakeTool("github_pr", "manage pull requests"));
        // 精确匹配 "Git"（大小写不敏感）
        reg.register(new FakeTool("Git", "version control"));
        reg.register(new ToolSearchTool(reg)); // 必须注册,否则 get 返回 null
        String result = search(reg, "Git").content();
        assertTrue(result.contains("- Git —"), "精确匹配 Git 应排在最前");
        assertTrue(result.indexOf("- github_pr") > result.indexOf("- Git"),
                "github_pr 应排在精确匹配后");
        assertTrue(result.indexOf("logger_tool") > result.indexOf("github_pr"),
                "logger_tool 应排在名称包含后");
    }

    /** 同级别字母序(notes/89 R95 + notes/105 D1):同级命中按名字母序排列。 */
    @Test
    void sameTierResultsSortedAlphabetically() throws Exception {
        ToolRegistry reg = new ToolRegistry();
        // 两个工具都是"名称包含"命中(关键词 alpha);名字母序应 z_alpha 在 a_alpha 后
        reg.register(new FakeTool("z_alpha_tool", "zzz tool"));
        reg.register(new FakeTool("a_alpha_tool", "aaa tool"));
        reg.register(new ToolSearchTool(reg));
        String result = search(reg, "alpha").content();
        int aPos = result.indexOf("- a_alpha_tool");
        int zPos = result.indexOf("- z_alpha_tool");
        assertTrue(aPos >= 0 && zPos >= 0, "两个同级命中都应出现: " + result);
        assertTrue(aPos < zPos, "同级应按名字母序:a_alpha_tool 应在 z_alpha_tool 前(aPos=%d zPos=%d)".formatted(aPos, zPos));
    }

    /** 无匹配分支(notes/143 D1):不存在的关键词 → "未找到匹配" + 全量清单。 */
    @Test
    void noMatchShowsNotFoundWithInventory() throws Exception {
        String result = search(registry(), "zzzz_nonexistent").content();
        assertTrue(result.contains("未找到匹配"), "无匹配应含未找到提示: " + result);
        assertTrue(result.contains("zzzz_nonexistent"), "提示应含查询关键词: " + result);
        assertTrue(result.contains("共 ") && result.contains("个工具可用"),
                "无匹配应回退全量清单含总数(notes/143 D1): " + result);
        assertTrue(result.contains("建议"), "无匹配应含搜索建议(notes/168 D1): " + result);
    }

    /** 动态注册可见性(notes/236 G46,round 299):javadoc D3 契约——持有 registry 引用而非快照,
     *  注册新工具后(如 MCP connectMcp 运行期注册)下一次搜索立刻可见。防未来误改成快照。 */
    @Test
    void dynamicallyRegisteredToolIsImmediatelySearchable() throws Exception {
        ToolRegistry reg = new ToolRegistry();
        reg.register(new ReadTool());
        reg.register(new ToolSearchTool(reg));
        // 注册前:搜不到 db_query
        String before = search(reg, "db_query").content();
        assertFalse(before.contains("- db_query"), "注册前不应命中 db_query: " + before);
        // 运行期注册(模拟 MCP connectMcp 注册路径)
        reg.register(new FakeTool("db_query", "execute SQL queries against the connected database"));
        String after = search(reg, "db_query").content();
        assertTrue(after.contains("- db_query"), "动态注册后应立刻可检索(javadoc D3 契约): " + after);
        assertTrue(after.contains("[MCP db]"), "动态注册的 MCP 工具应带来源标注: " + after);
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
