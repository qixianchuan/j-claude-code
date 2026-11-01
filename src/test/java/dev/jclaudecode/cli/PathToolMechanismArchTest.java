package dev.jclaudecode.cli;

import com.fasterxml.jackson.databind.JsonNode;
import dev.jclaudecode.loop.AgentLoop;
import dev.jclaudecode.tool.ToolSpec;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 挂账 1 机制收口的架构一致性测试:凡 spec 声明了 {@code file_path} / {@code path}
 * 参数的默认工具,必须登记进 {@link AgentLoop#PATH_PARAM_FIELDS} —— preflight 按这张表
 * 计算真实 insideCwd。
 *
 * <p>为什么需要:登记遗漏的形态是"新增只读路径工具忘了挂机制" —— 权限门把它当无路径
 * 工具恒传 insideCwd=true,区外读在沙箱/plan 模式被当区内只读放行,静默越界。
 * 这类缺陷单靠行为测试防不住(每个工具单测各自看,没人盯着全局对应关系),用"注册表
 * 与机制表全等"的架构断言把它钉在 CI 上。{@code Cli.defaultTools()} 是注册的权威来源
 * (TaskTool 在其后单独注册,spec 无路径参数,不涉及本表)。
 */
class PathToolMechanismArchTest {

    @Test
    void mechanismTableExactlyMatchesRegisteredPathTools() {
        Map<String, String> declared = new HashMap<>();
        for (ToolSpec spec : Cli.defaultTools().specs()) {
            String field = declaredPathField(spec);
            if (field != null) {
                declared.put(spec.name(), field);
            }
        }
        assertEquals(AgentLoop.PATH_PARAM_FIELDS, declared,
                "声明了 file_path/path 的默认工具必须与 AgentLoop.PATH_PARAM_FIELDS 一一对应;"
                        + "漏登记 = 该工具的区外读在沙箱/plan 模式静默放行(挂账 1 复发),"
                        + "多登记/字段名不符 = 机制表失真");
    }

    /** 取 spec 声明的路径参数名;两个都声明视为契约异常,直接红并给出修法。 */
    private static String declaredPathField(ToolSpec spec) {
        JsonNode properties = spec.parameters().path("properties");
        boolean hasFile = properties.has("file_path");
        boolean hasPath = properties.has("path");
        if (hasFile && hasPath) {
            throw new AssertionError("spec " + spec.name()
                    + " 同时声明 file_path 与 path —— PATH_PARAM_FIELDS 无法表达,请统一字段或扩展机制");
        }
        if (hasFile) {
            return "file_path";
        }
        return hasPath ? "path" : null;
    }

    /**
     * R541(P2-7)：机制其实由**两张表**拼成 —— {@code PATH_PARAM_FIELDS} 算 insideCwd，
     * {@code primaryValue()} 取规则匹配用的主值。旧断言只钉了前者，于是 RepoMap 出现在
     * PATH_PARAM_FIELDS 却不在 primaryValue 的 switch 里：目录级规则（{@code RepoMap(src)}）
     * 永远不命中，只剩整工具粒度且无人报警。本用例把两张表钉成双向一致。
     */
    @Test
    void primaryValueTableCoversEveryRegisteredPathTool() throws Exception {
        java.lang.reflect.Method m = AgentLoop.class
                .getDeclaredMethod("primaryValue", String.class, JsonNode.class);
        m.setAccessible(true);
        for (Map.Entry<String, String> e : AgentLoop.PATH_PARAM_FIELDS.entrySet()) {
            JsonNode input = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance
                    .objectNode().put(e.getValue(), "x/y");
            Object got = m.invoke(null, e.getKey(), input);
            assertEquals("x/y", got, "机制两张表不一致：" + e.getKey()
                    + " 在 PATH_PARAM_FIELDS 里声明了 " + e.getValue()
                    + "，但 primaryValue 取不到主值（取不到 = 带参规则永不命中）");
        }
    }
}
