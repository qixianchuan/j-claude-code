package dev.jclaudecode.tool;

/**
 * 工具执行的文本结果,将作为 tool_result 的 content 回填给模型(FR-21)。
 */
public record ToolResult(String content) {

    public static ToolResult of(String content) {
        return new ToolResult(content);
    }
}
