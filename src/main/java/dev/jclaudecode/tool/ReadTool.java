package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Read 工具(FR-11 / ADR-003):读文件(可带行号窗)或列目录。
 * - 只读工具:路径在 cwd 内时权限门自动放行;
 * - 单文件内容上限约 1 MiB,超出截断并标注(FR-17);
 * - offset/limit 同时给出时输出带行号的行窗(为后续 Edit 定位打底)。
 *
 * 越界策略与写工具不同:越界读不直接拒绝,而是走 {@code ctx.askPermission()}
 * 动态询问(headless 下回调为 null,等价于拒绝)—— 读仓库外的参考文件是合理诉求,
 * 应当给用户一次确认的机会。
 *
 * 协作:读取成功后向 {@link FileStateCache} 登记 (mtime, size),
 * 这是 Edit 的 read-before-write 所需的前置证据(ADR-003)。
 */
public final class ReadTool implements Tool {

    public static final String NAME = "Read";
    /** 单文件内容的字符上限;超限截断并标注,避免一个日志文件挤爆上下文(FR-17)。 */
    private static final long MAX_FILE_CHARS = 1_000_000;
    /** 列目录最多输出多少条目。 */
    private static final int MAX_DIR_ENTRIES = 200;

    /**
     * @return 本工具的契约:必填 {@code file_path},可选 {@code offset}(1 起)、{@code limit};
     *         readOnly=true、destructive=false
     */
    @Override
    public ToolSpec spec() {
        ObjectNode properties = JsonNodeFactory.instance.objectNode();
        ObjectNode path = properties.putObject("file_path");
        path.put("type", "string");
        path.put("description", "要读取的文件或目录路径(相对工作目录)");
        ObjectNode offset = properties.putObject("offset");
        offset.put("type", "integer");
        offset.put("description", "起始行号(1 起),可选;与 limit 同用时输出行号");
        ObjectNode limit = properties.putObject("limit");
        limit.put("type", "integer");
        limit.put("description", "最多读取行数,可选");

        ObjectNode parameters = JsonNodeFactory.instance.objectNode();
        parameters.put("type", "object");
        parameters.set("properties", properties);
        parameters.putArray("required").add("file_path");
        return new ToolSpec(NAME,
                "读取文件内容(可指定行窗)或列出目录条目;超大文件会被截断标注。",
                parameters, true, false);
    }

    /**
     * 读取文件内容(可带行窗)或列出目录条目。
     *
     * <p>前置条件:{@code file_path} 非空且解析得到的目标存在(普通文件或目录)。
     * 越界路径会先经 {@code ctx.askPermission()} 询问,被拒则抛 {@link ToolException}。
     *
     * <p>边界行为:
     * - 只有给了 {@code offset} 或 {@code limit} 才进入"带行号的行窗"模式,否则输出原文;
     * - 未给 limit 时按 {@code Long.MAX_VALUE} 处理,内部会夹紧到文件末尾(防止
     *   {@code offset + limit - 1} 溢出成负数而静默返回空内容);
     * - {@code offset} 超过总行数时输出"(起始行超出文件行数)"而不是空白;
     * - 内容超过 {@link #MAX_FILE_CHARS} 时截断并标注。
     *
     * @param ctx   工具上下文(提供工作目录、权限回调与文件状态缓存)
     * @param input 模型入参:{@code file_path}(必填)、{@code offset} / {@code limit}(可选)
     * @return 文件内容(或目录清单),末尾已统一截断
     * @throws ToolException 路径越界且被拒、目标不存在、文件不是 UTF-8 文本
     * @throws IOException   读文件/列目录失败
     */
    @Override
    public ToolResult invoke(ToolContext ctx, JsonNode input)
            throws ToolException, IOException {
        Path target = PathSafety.resolve(ctx.cwd(), input.path("file_path").asText(""));
        // 越界读取 → 动态询问(notes/13 D5 / FR-20 v0.2):非交互层(headless)askPermission 为拒绝
        if (!PathSafety.isInside(ctx.cwd(), target)) {
            if (ctx.askPermission() == null
                    || !ctx.askPermission().ask(NAME, input, "路径在工作目录之外: " + target)) {
                throw new ToolException("路径在工作目录之外,已拒绝: " + target
                        + "(可把该路径加入允许规则,或在确认后访问)");
            }
        }

        if (Files.isDirectory(target)) {
            return listDirectory(target);
        }
        if (!Files.isRegularFile(target)) {
            throw new ToolException("文件不存在或不可读: " + target);
        }

        boolean windowed = input.path("offset").isIntegralNumber() || input.path("limit").isIntegralNumber();
        long offset = input.path("offset").isIntegralNumber() ? Math.max(1, input.path("offset").asLong()) : 1;
        long limit = input.path("limit").isIntegralNumber() && input.path("limit").asLong() > 0
                ? input.path("limit").asLong()
                : Long.MAX_VALUE;

        List<String> lines = readTextLines(target);
        StringBuilder content = new StringBuilder();
        content.append("### ").append(target.getFileName()).append(" (").append(lines.size()).append(" 行)\n");
        if (windowed) {
            // 未给 limit 时 limit 为 Long.MAX_VALUE,`offset + limit - 1` 对 offset >= 2 会溢出成负数,
            // 导致静默返回空内容(模型误以为文件为空)。故先按剩余行数夹紧。
            long end = (limit >= Long.MAX_VALUE - offset) ? lines.size() : Math.min(lines.size(), offset + limit - 1);
            // 空文件时 end 会被夹到 0,而循环从 offset 开始本就不会执行;这里保证 end 不小于
            // offset-1,使 end 恒为"[已读到的最后一行]",后续 "剩余 N 行" 的判定才正确
            end = Math.max(end, offset - 1);
            if (offset > lines.size()) {
                content.append("(起始行超出文件行数)");
            }
            for (long i = offset; i <= end; i++) {
                content.append(String.format("%6d\t%s%n", i, lines.get((int) i - 1)));
            }
            if (end < lines.size()) {
                content.append("…(剩余 ").append(lines.size() - end).append(" 行未显示)");
            }
        } else {
            for (String line : lines) {
                content.append(line).append('\n');
                if (content.length() > MAX_FILE_CHARS) {
                    content.append("…(文件过大,已截断)");
                    break;
                }
            }
        }
        if (content.length() > MAX_FILE_CHARS) {
            content.setLength((int) MAX_FILE_CHARS);
            content.append("\n…(文件过大,已截断)");
        }
        // read-before-write 支持:记录 路径→(mtime,size),供 Edit 校验(ADR-003)
        ctx.fileState().markRead(target, Files.getLastModifiedTime(target).toMillis(), Files.size(target));
        return ToolResult.of(TruncateService.truncate(content.toString(), 0).content());
    }

    /**
     * 按 UTF-8 读取全部行;非文本内容(二进制 / GBK 等)转成可读的 {@link ToolException},
     * 避免把 {@code Input length = 1} 这类底层信息抛给模型导致其无法自行纠正。
     *
     * @param target 已确认存在的普通文件
     * @return 按行切分的内容
     * @throws ToolException 文件不是合法 UTF-8 文本
     * @throws IOException   其它读失败
     */
    private static List<String> readTextLines(Path target) throws ToolException, IOException {
        try {
            return Files.readAllLines(target, StandardCharsets.UTF_8);
        } catch (CharacterCodingException e) {
            throw new ToolException("文件不是 UTF-8 文本(疑似二进制或 GBK 编码),无法按文本读取: "
                    + target.getFileName());
        }
    }

    /**
     * 列出目录下条目(只一层,不递归),按文件名排序,dir/file 前缀区分类型。
     *
     * @param dir 目标目录
     * @return 形如 {@code ### 目录名/} + {@code dir  xxx} / {@code file xxx} 的清单
     * @throws IOException 列目录失败
     */
    private static ToolResult listDirectory(Path dir) throws IOException {
        List<Path> entries;
        try (Stream<Path> stream = Files.list(dir)) {
            entries = stream.sorted(Comparator.comparing(p -> p.getFileName().toString())).toList();
        }
        // 根目录 getFileName() 返回 null,直接 toString 会 NPE
        String dirName = dir.getFileName() == null ? dir.toString() : dir.getFileName().toString();
        StringBuilder content = new StringBuilder("### ").append(dirName).append("/\n");
        int shown = 0;
        for (Path entry : entries) {
            if (shown >= MAX_DIR_ENTRIES) {
                content.append("…(条目过多,仅显示前 ").append(MAX_DIR_ENTRIES).append(" 个)");
                break;
            }
            content.append(Files.isDirectory(entry) ? "dir  " : "file ")
                    .append(entry.getFileName()).append('\n');
            shown++;
        }
        return ToolResult.of(content.toString());
    }
}
