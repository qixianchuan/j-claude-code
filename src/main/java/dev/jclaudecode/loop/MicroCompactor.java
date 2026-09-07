package dev.jclaudecode.loop;

import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import dev.jclaudecode.model.Role;

import java.util.ArrayList;
import java.util.List;

/**
 * 轻量微压缩(notes/11 §5):不调用 LLM,只把<b>旧</b> tool_result 的内容换成占位符。
 *
 * <p>为什么单独有这一层:会话里最占地方的是工具输出(一份文件全文、一次 grep 结果动辄几千 token),
 * 而这些内容一旦被模型读完就几乎不会再被引用。清掉它们能在零成本、零延迟的前提下腾出大量空间,
 * 因此 {@code AgentLoop} 在请求前<b>先试微压缩</b>,只有"清完仍超窗口"时才升级到
 * {@link AutoCompactor} 的全量 LLM 摘要压缩。
 *
 * <p><b>API 不变量</b>:本类只替换 tool_result 的 {@code content},绝不删除块、绝不改变消息顺序或角色,
 * 因此 assistant 消息里的每个 {@code tool_use} 依然紧随其配对的 {@code tool_result} —— 这是
 * Anthropic 要求的硬性顺序,拆开就会 400。
 *
 * <p><b>只产出视图,不改写会话</b>:{@link #microcompact} 返回新列表供本次请求使用,
 * 会话里的原始工具输出保持完整(后续 resume/审计仍能看到),代价是下次请求要重新清一遍。
 */
public final class MicroCompactor {

    /** 保留最近 N 条消息不清除(保护"最近窗口")。 */
    private static final int KEEP_RECENT = 4;

    private MicroCompactor() {
    }

    /**
     * 对消息列表中的旧 tool_result 执行微压缩(清空工具输出内容)。
     *
     * <p>只处理下标小于 {@code size - KEEP_RECENT} 的 USER 消息:最近若干条是模型正在"盯着"的上下文,
     * 清掉会让模型看不到刚读到的内容而被迫重读;更旧的才替换为占位符。
     * 非 USER 消息与不含 tool_result 的消息原样保留。
     *
     * @param messages 原始消息列表(不会被修改)
     * @return 微压缩后的新消息列表;消息条数不足或无可压缩内容时返回原列表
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

    /**
     * 统计有多少 tool_result 被微压缩了(按下标逐块比对内容是否变化)。
     *
     * <p>仅用于诊断与测试(例如 UI 提示"已清理 N 条旧工具输出"),不参与压缩决策。
     *
     * @param original  微压缩前的消息列表
     * @param compacted {@link #microcompact} 的返回值
     * @return 内容被替换掉的 tool_result 条数
     */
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
