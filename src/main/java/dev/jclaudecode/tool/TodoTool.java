package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.util.List;

/**
 * Todo 工具(notes/372,阶段十 G58;学自 Claude Code 的任务清单):
 * 让模型把长任务拆成结构化条目并维护状态——进度可见、步骤不漏。
 *
 * <p><b>为什么是工具而不是 slash 命令</b>:清单的读者首先是**模型自己**
 * (跨轮次回忆"还剩哪步"),其次才是用户(/todo 查看)。工具形态让模型
 * 在计划时主动建档、每完成一步主动勾选。
 *
 * <p>动作集:add / update / list / remove;update 的 status/text 传 null 表示不改该字段。
 * 状态机 pending → in_progress → completed(见 {@link TodoStore})。
 */
public final class TodoTool implements Tool {

    public static final String NAME = "Todo";

    private final TodoStore store;

    /** @param store 项目级清单存储 */
    public TodoTool(TodoStore store) {
        this.store = store;
    }

    @Override
    public ToolSpec spec() {
        ObjectNode properties = JsonNodeFactory.instance.objectNode();
        ObjectNode action = properties.putObject("action");
        action.put("type", "string");
        action.putArray("enum").add("add").add("update").add("list").add("remove");
        action.put("description", "add=新增;update=改状态/文本;list=查看;remove=删除");
        properties.putObject("text").put("type", "string")
                .put("description", "任务文本(add 必填;update 可选,不传不改)");
        properties.putObject("id").put("type", "integer")
                .put("description", "任务编号(update/remove 必填;add/list 忽略)");
        ObjectNode status = properties.putObject("status");
        status.put("type", "string");
        status.putArray("enum").add("pending").add("in_progress").add("completed");
        status.put("description", "新状态(update 可选,不传不改)");

        ObjectNode parameters = JsonNodeFactory.instance.objectNode();
        parameters.put("type", "object");
        parameters.set("properties", properties);
        parameters.putArray("required").add("action");
        return new ToolSpec(NAME,
                "维护任务清单:长任务先 add 拆条目,开工置 in_progress,完成置 completed——"
                        + "让用户和你自己都能看到进度。",
                parameters, false, false);
    }

    @Override
    public ToolResult invoke(ToolContext ctx, JsonNode input) throws ToolException, IOException {
        String action = input.path("action").asText("");
        switch (action) {
            case "add" -> {
                String text = input.path("text").asText("");
                if (text.isBlank()) {
                    throw new ToolException("add 需要非空的 text。");
                }
                int id = store.add(text);
                return ToolResult.of("已添加任务 #" + id + ":" + text.strip());
            }
            case "update" -> {
                int id = input.path("id").asInt(-1);
                TodoStore.Status status = parseStatus(input.path("status").asText(null));
                String text = input.path("text").isTextual() ? input.path("text").asText() : null;
                if (id < 0 || (status == null && text == null)) {
                    throw new ToolException("update 需要 id 与 status/text 至少其一。");
                }
                if (!store.update(id, status, text)) {
                    throw new ToolException("任务 #" + id + " 不存在;先用 list 查看。");
                }
                return ToolResult.of("已更新任务 #" + id + ".");
            }
            case "remove" -> {
                int id = input.path("id").asInt(-1);
                if (id < 0) {
                    throw new ToolException("remove 需要 id。");
                }
                return ToolResult.of(store.remove(id)
                        ? "已删除任务 #" + id + "."
                        : "任务 #" + id + " 不存在。");
            }
            case "list" -> {
                return ToolResult.of(store.render());
            }
            default -> throw new ToolException(
                    "未知 action: " + action + "(可用: add / update / list / remove)");
        }
    }

    private static TodoStore.Status parseStatus(String raw) throws ToolException {
        if (raw == null || raw.isBlank() || "null".equals(raw)) {
            return null;
        }
        TodoStore.Status status = TodoStore.Status.of(raw);
        if (status == null) {
            throw new ToolException("status 只能是 pending / in_progress / completed。");
        }
        return status;
    }

    /** 供 /todo 与系统提示词引用的动作清单。 */
    public static List<String> actions() {
        return List.of("add", "update", "list", "remove");
    }
}
