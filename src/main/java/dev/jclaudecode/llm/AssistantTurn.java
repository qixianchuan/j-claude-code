package dev.jclaudecode.llm;

import dev.jclaudecode.model.ContentBlock;

import java.util.List;

/**
 * 一次模型调用(turn)的结果:本轮 assistant 的内容块 + 停因。
 * 停因为 "tool_use" 时,loop 应执行工具并继续;为 "end_turn" 时任务完成。
 *
 * <p>本结构刻意保持协议中立:{@code blocks} 既可以是 Anthropic 的 content 块,
 * 也可以是由 OpenAI 的 content + tool_calls 拼出来的等价形态,loop 侧无需区分供应商。
 *
 * @param blocks     本轮全部内容块,按模型生成顺序排列(text / thinking / tool_use)
 * @param stopReason 停因字符串({@code end_turn} / {@code tool_use} / {@code max_tokens} …);
 *                   个别供应商可能返回 null(流异常中断时)
 * @param usage      本轮用量(notes/337);供应商未回时为 {@link Usage#UNKNOWN}
 */
public record AssistantTurn(List<ContentBlock> blocks, String stopReason, Usage usage) {

    /** 兼容构造器:未提供用量时按"未知"处理(既有适配器与测试零改动)。 */
    public AssistantTurn(List<ContentBlock> blocks, String stopReason) {
        this(blocks, stopReason, Usage.UNKNOWN);
    }

    /**
     * 模型是否在等工具结果。
     *
     * @return true = 停因为 {@code tool_use}(是 loop 继续循环的唯一依据);
     *         停因为 null 或其它值时返回 false
     */
    public boolean wantsToolUse() {
        return "tool_use".equals(stopReason);
    }

    /**
     * 本轮模型请求的工具调用(按出现顺序)。
     *
     * <p>注意本方法只做"有没有"的过滤,不校验参数合法性 —— 入参解析失败的块仍会返回,
     * 由工具执行阶段给出错误。
     *
     * @return tool_use 块列表;无工具调用时为空列表(非 null)
     */
    public List<ContentBlock.ToolUse> toolUses() {
        return blocks.stream()
                .filter(ContentBlock.ToolUse.class::isInstance)
                .map(ContentBlock.ToolUse.class::cast)
                .toList();
    }
}
