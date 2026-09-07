package dev.jclaudecode.tool;

/**
 * 工具执行的文本结果,将作为 tool_result 的 content 回填给模型(FR-21)。
 *
 * 设计取舍:
 * - 只承载一段文本,不承载结构化数据:所有 Provider 的 tool_result 都能吃文本,
 *   而结构化结果各家 schema 不一;需要多段输出(如"文件路径 + 内容")在文本里自行标注;
 * - 成功/失败的区分不在这里 —— 失败走 {@link ToolException},
 *   由执行器转成带 is_error 标记的 tool_result,避免"成功返回了错误信息"这种歧义;
 * - 体积上限由各工具与 {@link TruncateService} 保证,本 record 不做隐式截断。
 */
public record ToolResult(String content) {

    /**
     * 构造结果。
     *
     * @param content 回填给模型的文本;可为 null(等价于空串的语义由消费方决定)
     * @return 结果对象
     */
    public static ToolResult of(String content) {
        return new ToolResult(content);
    }
}
