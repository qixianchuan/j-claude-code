package dev.jclaudecode.loop;

import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import dev.jclaudecode.model.Role;

import java.util.ArrayList;
import java.util.List;

/**
 * 轻量微压缩(notes/11 §5):
 * 把旧工具结果的内容清空,腾出大量空间(工具输出往往很长),几乎零成本。
 * 不需要 LLM 调用;只替换 tool_result 的 content 为占位符。
 */
public final class MicroCompactor {

    /** 保留最近 N 条消息不清除(保护"最近窗口")。 */
    private static final int KEEP_RECENT = 4;

    private MicroCompactor() {
    }

    /**
     * 对消息列表中的旧 tool_result 执行微压缩(清空工具输出内容)。
     *
     * @param messages  原始消息列表(不修改原列表)
     * @return 微压缩后的新消息列表;如果没有可压缩的,返回原列表
     */
    public static List<Message> microcompact(List<Message> messages) {
        if (messages.size() <= KEEP_RECENT) {
            return messages; // 消息太少,不值得压缩
        }

        List<Message> result = new ArrayList<>();
        int compressUpTo = messages.size() - KEEP_RECENT;

        for (int i = 0; i < messages.size(); i++) {
            Message msg = messages.get(i);
            if (i < compressUpTo && msg.role() == Role.USER) {
                // 检查是否包含 tool_result 块
                List<ContentBlock> blocks = msg.content();
                boolean hasToolResult = blocks.stream()
                        .anyMatch(b -> b instanceof ContentBlock.ToolResult);

                if (hasToolResult) {
                    // 替换 tool_result 的 content 为占位符
                    List<ContentBlock> cleaned = new ArrayList<>();
                    for (ContentBlock b : blocks) {
                        if (b instanceof ContentBlock.ToolResult tr) {
                            cleaned.add(new ContentBlock.ToolResult(
                                    tr.toolUseId(), "[旧工具结果已清除]", tr.isError()));
                        } else {
                            cleaned.add(b);
                        }
                    }
                    result.add(new Message(msg.role(), cleaned));
                    continue;
                }
            }
            result.add(msg);
        }
        return result;
    }

    /** 统计有多少 tool_result 被微压缩了。 */
    public static int countCompacted(List<Message> original, List<Message> compacted) {
        int count = 0;
        for (int i = 0; i < Math.min(original.size(), compacted.size()); i++) {
            List<ContentBlock> orig = original.get(i).content();
            List<ContentBlock> comp = compacted.get(i).content();
            if (orig.size() == comp.size()) {
                for (int j = 0; j < orig.size(); j++) {
                    if (orig.get(j) instanceof ContentBlock.ToolResult ot
                            && comp.get(j) instanceof ContentBlock.ToolResult ct
                            && !ot.content().equals(ct.content())) {
                        count++;
                    }
                }
            }
        }
        return count;
    }
}
