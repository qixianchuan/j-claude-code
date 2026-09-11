package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Edit 工具(FR-12 / ADR-003):基于字符串的精确替换。
 * 校验链(notes/02 §D Edit 契约):
 * 1. new_string ≠ old_string(模型侧失误防护);
 * 2. read-before-write:文件必须先经 Read 记录到 FileStateCache;
 * 3. mtime 过期校验:读取后被外部改动 → 拒绝;
 * 4. old_string 必须存在,且(除非 replace_all)在文件中唯一;
 * 5. 写入成功后刷新缓存记录。
 *
 * 不变量:本工具从不重写整个文件——只替换命中的片段,因此不会悄悄改动无关内容
 * (注释、导入、行尾)的字节;写入固定用 UTF-8,读取失败(二进制/GBK)按可读错误拒绝。
 *
 * 协作:{@link PathSafety} 保证目标在 cwd 内,{@link FileStateCache} 提供 read-before-write
 * 与 mtime 过期校验所需的读时状态,{@link PermissionGate} 在执行前按 readOnly=false 询问。
 */
public final class EditTool implements Tool {

    public static final String NAME = "Edit";

    /**
     * @return 本工具的契约:必填 {@code file_path} / {@code old_string} / {@code new_string},
     *         可选 {@code replace_all};readOnly=false、destructive=false
     *         (覆盖既有内容是写操作,但是局部的、可回退的)
     */
    @Override
    public ToolSpec spec() {
        ObjectNode properties = JsonNodeFactory.instance.objectNode();
        properties.putObject("file_path").put("type", "string")
                .put("description", "要修改的文件路径(相对工作目录;请先 Read 该文件)");
        properties.putObject("old_string").put("type", "string")
                .put("description", "要替换的原文(必须在文件中唯一出现;建议含 2-3 行上下文)");
        properties.putObject("new_string").put("type", "string")
                .put("description", "替换后的新文本(必须与 old_string 不同)");
        properties.putObject("replace_all").put("type", "boolean")
                .put("description", "true = 替换所有出现(默认 false,仅允许唯一匹配)");

        ObjectNode parameters = JsonNodeFactory.instance.objectNode();
        parameters.put("type", "object");
        parameters.set("properties", properties);
        parameters.putArray("required").add("file_path").add("old_string").add("new_string");
        return new ToolSpec(NAME,
                "对文件做精确文本替换(只改你指定的片段,不重写整个文件)。",
                parameters, false, false);
    }

    /**
     * 对目标文件做一次精确文本替换。
     *
     * <p>前置条件:① 该文件必须已经过 Read({@link FileStateCache} 里有记录);
     * ② 读取之后文件 mtime 未变;③ {@code old_string} 非空且与 {@code new_string} 不同;
     * ④ 未开 {@code replace_all} 时 {@code old_string} 在文件中恰出现一次。
     * 任一条不满足都抛 {@link ToolException},不做任何写入(先校验后落盘)。
     *
     * <p>边界行为:文件路径为空 → {@link PathSafety} 抛错;目标不存在或不是普通文件 → 抛错;
     * 写入完成后用<b>写后</b>的真实 mtime/size 刷新缓存,使同一轮内的连续 Edit 不被误判为
     * "被外部修改过"。
     *
     * @param ctx   工具上下文(提供工作目录与文件状态缓存)
     * @param input 模型入参:{@code file_path} / {@code old_string} / {@code new_string}
     *              / {@code replace_all}(默认 false)
     * @return 汇总文本:替换处数、文件名、旧片段与新片段
     * @throws ToolException 参数非法、越界、未先读、mtime 过期、old_string 缺失或不唯一、非 UTF-8 文本
     * @throws IOException   文件系统读写失败
     */
    @Override
    public ToolResult invoke(ToolContext ctx, JsonNode input)
            throws ToolException, IOException {
        Path target = PathSafety.resolveInside(ctx.cwd(), input.path("file_path").asText(""));
        String oldString = input.path("old_string").asText("");
        String newString = input.path("new_string").asText("");
        boolean replaceAll = input.path("replace_all").asBoolean(false);

        if (oldString.isEmpty()) {
            throw new ToolException("old_string 不能为空。");
        }
        if (oldString.equals(newString)) {
            throw new ToolException("new_string 必须与 old_string 不同。");
        }
        if (!Files.isRegularFile(target)) {
            throw new ToolException("文件不存在或不可编辑: " + target);
        }

        // read-before-write + mtime 过期校验(ADR-003)
        FileStateCache.FileState recorded = ctx.fileState().get(target);
        if (recorded == null) {
            throw new ToolException("请先用 Read 读取该文件,再执行 Edit: " + target.getFileName());
        }
        FileTime mtime = Files.getLastModifiedTime(target);
        if (mtime.toMillis() != recorded.mtimeMillis()) {
            throw new ToolException("文件在读取后被外部修改过(mtime 变化),请重新 Read 后再 Edit: "
                    + target.getFileName());
        }

        String content = readTextFile(target);

        // 统计出现次数
        int first = content.indexOf(oldString);
        if (first < 0) {
            throw new ToolException("old_string 在文件中不存在(注意大小写与引号风格)。");
        }
        int occurrences = countOccurrences(content, oldString);
        if (!replaceAll && occurrences > 1) {
            throw new ToolException("old_string 在文件中出现 " + occurrences + " 次,不唯一;"
                    + "请补充上下文使其唯一,或显式设置 replace_all=true。");
        }

        // 两条分支必须同为"字面替换":newString 是替换串,$ / \ 在其中是元字符。
        // 未 quoteReplacement 时 "cost: $1" 抛 IndexOutOfBoundsException,
        // "C:\tmp" 被静默吞掉反斜杠 —— 与 replace_all 分支语义不一致(审查 round 28 修复)。
        String updated = replaceAll
                ? content.replace(oldString, newString)
                : content.replaceFirst(Pattern.quote(oldString), Matcher.quoteReplacement(newString));
        // 落盘前快照(notes/367,阶段十 G56):所有校验已过、只差写盘,此刻的内容
        // 就是"这次修改之前"的状态;/restore 依据它回滚
        ctx.checkpoints().record(EditTool.NAME, List.of(target));
        Files.writeString(target, updated, StandardCharsets.UTF_8);

        // 写后刷新缓存(必须用写后的真实 mtime —— 写入已改变 mtime,若记录写前的旧值,
        // 同一轮对同文件的第二次 Edit 会被误判"外部修改过",notes/28 守护测试捕获的真实 bug)
        ctx.fileState().markRead(target, Files.getLastModifiedTime(target).toMillis(), Files.size(target));

        String summary = "已替换 " + (replaceAll ? occurrences : 1) + " 处 → " + target.getFileName()
                + "\n旧: " + oldString
                + "\n新: " + newString;
        return ToolResult.of(summary);
    }

    /**
     * 读取 UTF-8 文本文件;非文本(二进制/GBK 等)转成可读的 {@link ToolException},
     * 避免把 {@code Input length = 1} 这类底层信息直接抛给模型(模型无法据此纠正)。
     *
     * @param target 已确认存在且可编辑的目标文件
     * @return 文件全文
     * @throws ToolException 文件不是合法 UTF-8 文本
     * @throws IOException   其它读失败(权限、磁盘错误)
     */
    private static String readTextFile(Path target) throws ToolException, IOException {
        try {
            return Files.readString(target, StandardCharsets.UTF_8);
        } catch (CharacterCodingException e) {
            throw new ToolException("文件不是 UTF-8 文本(疑似二进制或 GBK 编码),无法按文本编辑: "
                    + target.getFileName());
        }
    }

    /**
     * 统计不重叠出现的次数(每次匹配后跳过整个 needle)。
     *
     * <p>按不重叠计数而非滑动窗口:后续 {@code replaceAll} 分支走 {@code String#replace},
     * 它同样是不重叠替换,两者口径必须一致,否则"报 2 处、实际换 2 处"才对得上。
     *
     * @param haystack 被搜索的文本
     * @param needle   待查找的字面量
     * @return 出现次数(0 表示不存在)
     */
    private static int countOccurrences(String haystack, String needle) {
        int count = 0;
        int index = 0;
        while ((index = haystack.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }
}
