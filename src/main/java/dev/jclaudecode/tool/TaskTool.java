package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * 子代理派发工具(notes/323,学自 soloncode-ref SAEP task 分组模型,轮3 串行版):
 * 主代理把"探索/调研类"子任务委托给一个独立的子 Agent 循环执行,
 * 子循环的最终答复作为 tool_result 回填主会话。
 *
 * <p><b>依赖倒置</b>:tool 包不得反向依赖 loop 包,子循环的真实执行由交互层注入的
 * {@link SubAgentRunner} 承担;测试可注入假 runner。本工具只负责契约与入参校验,
 * 失败一律抛 {@link ToolException}(由执行器转 is_error 回给模型,FR-21)。</p>
 *
 * <p><b>只读约束</b>:子循环的工具集由 runner 侧静态限定为探索类(Read/Glob/Grep/RepoMap),
 * 本工具通过 description 向模型声明用途边界("只调研,不改代码,不跑命令")。</p>
 *
 * <p><b>事件归属</b>:子循环的工具开始/结束回调由 runner 侧加 {@code [task:NAME]} 前缀
 * (对应 SAEP 的 taskId 归组;轮4 并行时升级为分组呈现)。</p>
 */
public final class TaskTool implements Tool {

    /** 子代理执行器接缝:入参(子代理名, 子任务提示词),返回子循环最终答复文本。 */
    @FunctionalInterface
    public interface SubAgentRunner {
        String run(String subagent, String prompt) throws Exception;
    }

    /** 子代理名单(轮3 内置一个角色;轮5 起可由 ~/.jcc/agents/ 扩展)。 */
    private static final ObjectNode PARAMETERS = buildParameters();

    private static ObjectNode buildParameters() {
        ObjectNode prompt = JsonNodeFactory.instance.objectNode();
        prompt.put("type", "string");
        prompt.put("description", "子任务的完整提示词:要调研什么、期望得到什么形式的结论");
        ObjectNode subagent = JsonNodeFactory.instance.objectNode();
        subagent.put("type", "string");
        subagent.put("description", "子代理名,默认 explore(只读探索型)");
        ObjectNode props = JsonNodeFactory.instance.objectNode();
        props.set("prompt", prompt);
        props.set("subagent", subagent);
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        node.put("type", "object");
        node.set("properties", props);
        node.set("required", JsonNodeFactory.instance.arrayNode().add("prompt"));
        return node;
    }

    private final SubAgentRunner runner;

    public TaskTool(SubAgentRunner runner) {
        this.runner = runner;
    }

    @Override
    public ToolSpec spec() {
        return new ToolSpec("task",
                "派发一个只读子任务给子代理(独立上下文)执行:让它去读代码/检索/汇总,"
                        + "只调研不改代码不跑命令,返回结论摘要。适合大体量的探索工作,"
                        + "避免把大量中间过程塞进主对话。",
                PARAMETERS,
                true,   // 只读:子代理静态限定为探索类工具
                false);
    }

    @Override
    public ToolResult invoke(ToolContext ctx, JsonNode input) throws ToolException {
        if (input == null || !input.hasNonNull("prompt")
                || input.get("prompt").asText().isBlank()) {
            throw new ToolException("缺少必填参数 prompt(子任务提示词)。请给出要调研的完整任务描述。");
        }
        String prompt = input.get("prompt").asText().strip();
        String subagent = input.hasNonNull("subagent")
                ? input.get("subagent").asText().strip() : "explore";
        if (subagent.isEmpty()) {
            subagent = "explore";
        }
        try {
            String summary = runner.run(subagent, prompt);
            if (summary == null || summary.isBlank()) {
                throw new ToolException("子代理未返回任何结论。可将任务拆小后重试,或自己用 Read/Grep 直接调研。");
            }
            return new ToolResult("[" + subagent + "] " + summary);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ToolException("子任务被中断。");
        } catch (ToolException e) {
            throw e;
        } catch (Exception e) {
            throw new ToolException("子任务失败: " + rootMessage(e) + "。可拆小任务重试或改用只读工具直接调研。", e);
        }
    }

    private static String rootMessage(Throwable e) {
        Throwable cur = e;
        while (cur.getCause() != null && cur.getCause() != cur) {
            cur = cur.getCause();
        }
        String msg = cur.getMessage();
        return msg == null || msg.isBlank() ? cur.getClass().getSimpleName() : msg;
    }
}
