package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link TodoTool} 的 schema 自洽性与工具入参解析(补覆盖率,审查批次 15 建议项)。
 *
 * <p>既有的 {@code TodoToolTest} 把四条动作的主流程和主要错误分支都跑到了,
 * 但 {@code spec()} —— <b>模型唯一看到的工具契约</b> —— 一次都没被读过,覆盖率全裸。
 *
 * <p>因此重点不是刷行数,而是钉住一条<b>跨方法的一致性不变量</b>:
 * {@code spec()} 声明给模型的枚举,必须与 {@code invoke()} 实际接受的完全一致。
 * 两边靠手工同步,一旦漂移,后果很隐蔽:模型按 schema 发 {@code action:"delete"}
 * 或 {@code status:"in-progress"}(连字符),schema 说是合法值,运行时却抛
 * "未知 action"/"status 只能是 …" —— 模型无从纠正,只会反复重试或改口说工具坏了。
 * 这类缺陷不会让任何现有测试变红,因为现有测试从不读 schema。
 */
class TodoToolSpecTest {

    @TempDir
    Path dir;

    private final ObjectMapper mapper = new ObjectMapper();

    private TodoTool tool() {
        return new TodoTool(new TodoStore(dir));
    }

    private ToolContext ctx() {
        return new ToolContext(dir);
    }

    @SuppressWarnings("unchecked")
    private List<String> enumOf(TodoTool tool, String prop) {
        ObjectNode params = (ObjectNode) tool.spec().parameters();
        ObjectNode properties = (ObjectNode) params.get("properties");
        ObjectNode node = (ObjectNode) properties.get(prop);
        List<String> out = new ArrayList<>();
        node.get("enum").forEach(e -> out.add(e.asText()));
        return out;
    }

    /** schema 声明的 action 集合必须与 actions() 逐个相等,且真能被 invoke 接受。 */
    @Test
    void actionEnumMatchesActionsHelperAndIsActuallyAccepted() throws Exception {
        TodoTool tool = tool();
        List<String> declared = enumOf(tool, "action");
        assertEquals(TodoTool.actions(), declared,
                "spec() 的 action 枚举必须与 actions() 一致 —— 二者被系统提示词和 /todo 各自引用,漂移会自相矛盾");

        // 关键:schema 说合法的,invoke 必须真的收;否则模型按 schema 发值会被打回
        for (String a : declared) {
            String json = switch (a) {
                case "add" -> "{\"action\":\"add\",\"text\":\"t\"}";
                case "update" -> "{\"action\":\"update\",\"id\":1,\"status\":\"pending\"}";
                case "remove" -> "{\"action\":\"remove\",\"id\":1}";
                default -> "{\"action\":\"list\"}";
            };
            tool().invoke(ctx(), mapper.readTree(json)); // 不抛异常即通过
        }
    }

    /**
     * schema 的 status 枚举必须等于 {@link TodoStore.Status} 的全部 wire 值,且每个都能被接受。
     *
     * <p>每个状态都单独建 store 实例:先前复用同一实例时,第二个用例会因 #1 已在上一轮
     * 被更新掉而撞上"任务 #1 不存在",测的就不是枚举一致性而是 id 生命周期了。
     */
    @Test
    void statusEnumMatchesStoreWireValues() throws Exception {
        List<String> declared = enumOf(tool(), "status");
        List<String> actual = new ArrayList<>();
        for (TodoStore.Status s : TodoStore.Status.values()) {
            actual.add(s.wire); // 公开 final 字段
        }
        assertEquals(actual, declared,
                "schema 的 status 枚举必须与 TodoStore.Status 的 wire 值一致");

        for (String st : declared) {
            TodoTool fresh = tool();
            fresh.invoke(ctx(), mapper.readTree("{\"action\":\"add\",\"text\":\"t\"}"));
            fresh.invoke(ctx(), mapper.readTree(
                    "{\"action\":\"update\",\"id\":1,\"status\":\"" + st + "\"}"));
        }
    }

    /** action 是唯一必填项 —— 其余三项按文档都是可选。 */
    @Test
    void onlyActionIsRequired() {
        ObjectNode params = (ObjectNode) tool().spec().parameters();
        List<String> required = new ArrayList<>();
        params.get("required").forEach(e -> required.add(e.asText()));
        assertEquals(List.of("action"), required,
                "只有 action 必填;text/id/status 缺省都不该导致参数校验失败");
    }

    /** update 的 text 可选:不传就不改文本(此前无覆盖)。 */
    @Test
    void updateWithoutTextKeepsExistingText() throws Exception {
        TodoTool t = tool();
        t.invoke(ctx(), mapper.readTree("{\"action\":\"add\",\"text\":\"原始文本\"}"));
        t.invoke(ctx(), mapper.readTree("{\"action\":\"update\",\"id\":1,\"status\":\"in_progress\"}"));

        var list = t.invoke(ctx(), mapper.readTree("{\"action\":\"list\"}"));
        assertTrue(list.content().contains("原始文本"), "不传 text 时原文本应保留: " + list.content());
        // render() 用 [ ] / [~] / [x] 表示三态,不是 wire 名
        assertTrue(list.content().contains("[~]"), "in_progress 应渲染为 [~]: " + list.content());
    }

    /** remove 一个不存在的 id:返回提示而不是抛异常 —— 与 update 的处理刻意不同,需钉住。 */
    @Test
    void removeMissingIdReportsInsteadOfThrowing() throws Exception {
        var r = tool().invoke(ctx(), mapper.readTree("{\"action\":\"remove\",\"id\":999}"));

        assertTrue(r.content().contains("不存在"), "实际:" + r.content());
    }

    /** 负数/缺省 id 属参数错误,应抛 ToolException 而非静默。 */
    @Test
    void negativeOrMissingIdIsRejected() {
        ToolException e1 = assertThrows(ToolException.class,
                () -> tool().invoke(ctx(), mapper.readTree("{\"action\":\"remove\",\"id\":-1}")));
        assertTrue(e1.getMessage().contains("remove 需要 id"), "实际:" + e1.getMessage());

        assertThrows(ToolException.class,
                () -> tool().invoke(ctx(), mapper.readTree("{\"action\":\"remove\"}")));
        assertThrows(ToolException.class,
                () -> tool().invoke(ctx(), mapper.readTree("{\"action\":\"update\"}")));
    }

    /** 空白 text 视为未提供:add 报错,update 也因此无效。 */
    @Test
    void blankTextIsTreatedAsMissing() {
        assertThrows(ToolException.class,
                () -> tool().invoke(ctx(), mapper.readTree("{\"action\":\"add\",\"text\":\"   \"}")),
                "add 的空白 text 应报'需要非空的 text'");
    }

    /**
     * TodoTool 会写 {@code .jclaudecode/todos.json},故 readOnly 必须为 false。
     *
     * <p>这不是形式检查:权限门里 {@code readOnlyTool = toolReadOnly && insideCwd}
     * 决定是否自动放行。若这里误写 true,Todo 的写文件操作会被当成只读工具在 cwd 内
     * 直接放行 —— 静默失去一道权限确认。
     */
    @Test
    void todoToolIsNotReadOnlyBecauseItWritesState() {
        ToolSpec s = tool().spec();
        assertFalse(s.readOnly(),
                "TodoTool 会写 todos.json,声明为只读会让权限门把写操作当只读自动放行");
        assertFalse(s.destructive(), "删除单个 todo 是可恢复的,不属破坏性写入");
    }
}