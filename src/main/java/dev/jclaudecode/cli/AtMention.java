package dev.jclaudecode.cli;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * @文件引用展开(notes/373,阶段十 G61;学自 Claude Code/Gemini CLI 的 @-mention):
 * 输入里的 {@code @路径} 若指向存在的文件,展开为带头的引用块注入消息——
 * 省掉"先说看哪个文件、再等模型调 Read"的一个来回。
 *
 * <p><b>防误伤</b>:只展开"确实存在的文件";@字样出现在邮箱、社交回复里时
 * 目标不是文件,原样保留。路径含空格不支持(与三家参照一致,用引号包路径也不行——
 * 文档写明"先重命名或复制")。
 *
 * <p><b>限额</b>:单文件展开上限 {@link #MAX_FILE_CHARS};超限给头部+标注,
 * 剩余部分让模型用 Read 按需读——展开是便利,不是把大文件灌进对话的通道。
 */
public final class AtMention {

    /** @token 的匹配形态:非空白连续串(路径不含空格,见类注释)。 */
    private static final Pattern TOKEN = Pattern.compile("@(\\S+)");
    /** 单文件展开的字符上限。 */
    public static final int MAX_FILE_CHARS = 2000;

    private AtMention() {
    }

    /**
     * 展开输入中的 @文件引用。
     *
     * @param cwd   相对路径的基准目录
     * @param input 用户原始输入
     * @return 展开后的文本;没有任何引用命中时原样返回(逐字不变)
     */
    public static String expand(Path cwd, String input) {
        if (input == null || !input.contains("@")) {
            return input;
        }
        Matcher matcher = TOKEN.matcher(input);
        StringBuilder sb = new StringBuilder();
        int last = 0;
        boolean changed = false;
        while (matcher.find()) {
            Path file = resolveSafely(cwd, matcher.group(1));
            if (file == null || !Files.isRegularFile(file)) {
                continue; // 不是文件,保留原样
            }
            sb.append(input, last, matcher.start());
            sb.append(quoteBlock(matcher.group(1), file));
            last = matcher.end();
            changed = true;
        }
        if (!changed) {
            return input;
        }
        sb.append(input.substring(last));
        return sb.toString();
    }

    /** 解析相对/绝对路径;解析失败按"不存在"处理(展开是尽力而为)。 */
    private static Path resolveSafely(Path cwd, String raw) {
        try {
            return cwd.toAbsolutePath().normalize().resolve(raw).normalize();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String quoteBlock(String mention, Path file) {
        String content;
        try {
            content = Files.readString(file, StandardCharsets.UTF_8);
        } catch (Exception e) {
            // 读不出(二进制/权限)就不展开——原样保留 @token,模型可自行 Read 得到可读错误
            return "@" + mention;
        }
        String head = "\n--- 引用文件 @" + mention + " ---\n";
        if (content.length() <= MAX_FILE_CHARS) {
            return head + content.stripTrailing() + "\n--- 引用结束 ---\n";
        }
        return head + content.substring(0, MAX_FILE_CHARS).stripTrailing()
                + "\n…(超长已截断,全文请用 Read 工具读取: " + mention + ")\n--- 引用结束 ---\n";
    }
}
