package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Stream;

/**
 * Grep 工具(FR-14 / ADR-003):按正则搜索文件内容(只读)。
 * 输出 file:line:内容,默认最多 100 行,超出标注。
 *
 * 设计取舍:
 * - 逐行 {@code BufferedReader} + {@code Matcher#find()},不做整文件载入:仓库里可能有
 *   几十 MB 的日志/构建产物,整读会 OOM;超过 {@link #MAX_FILE_BYTES} 的文件直接跳过。
 * - 单文件读失败(权限、非 UTF-8)只跳过该文件,不中断整个搜索 —— 一次 Grep 的价值在于
 *   全局视图,不能因为一个打不开的文件全盘皆输。
 * - 文件顺序按<b>文件名</b>排序(与 Glob 一致),行内超长会被 {@code clip} 截断,
 *   保证返回的文本始终在可控预算内。
 *
 * 协作:{@link PathSafety} 限制搜索起点在 cwd 内;本工具 readOnly=true,
 * 路径在 cwd 内时 {@link PermissionGate} 自动放行。
 */
public final class GrepTool implements Tool {

    public static final String NAME = "Grep";
    /** 最多输出多少行匹配;超出仍统计总数并标注"仅显示前 N 行"。 */
    private static final int MAX_RESULTS = 100;
    /** 超过此体积的文件跳过:逐行扫描超大文件会拖垮一次搜索,且多半是构建产物/日志。 */
    private static final long MAX_FILE_BYTES = 4 * 1024 * 1024; // 跳过超大文件
    /** 单行输出的最大字符数(与 {@link #MAX_RESULTS} 共同约束返回体积)。 */
    private static final int MAX_LINE_CHARS = 200;

    /**
     * @return 本工具的契约:必填 {@code pattern}(正则),可选 {@code path}(默认 ".");
     *         readOnly=true、destructive=false
     */
    @Override
    public ToolSpec spec() {
        ObjectNode properties = JsonNodeFactory.instance.objectNode();
        properties.putObject("path").put("type", "string")
                .put("description", "搜索起始目录(相对工作目录,默认 \".\")");
        properties.putObject("pattern").put("type", "string")
                .put("description", "正则表达式,如 TODO|FIXME");

        ObjectNode parameters = JsonNodeFactory.instance.objectNode();
        parameters.put("type", "object");
        parameters.set("properties", properties);
        parameters.putArray("required").add("pattern");
        return new ToolSpec(NAME,
                "用正则搜索文件内容,返回 文件:行号:行 列表。",
                parameters, true, false);
    }

    /**
     * 在起始目录下按正则逐行搜索文件内容。
     *
     * <p>前置条件:{@code pattern} 非空白且是合法正则;起始目录必须存在且位于 cwd 内。
     *
     * <p>边界行为:无匹配时返回"(无匹配…)"提示;命中行数超过 {@link #MAX_RESULTS} 时
     * 只输出前 {@link #MAX_RESULTS} 行并附"匹配 N 个文件 / M 行"的总览;
     * 超过 {@link #MAX_FILE_BYTES} 的文件、以及读取失败的文件静默跳过。
     *
     * @param ctx   工具上下文,提供工作目录
     * @param input 模型入参:{@code pattern}(必填正则)、{@code path}(可选,默认 ".")
     * @return 形如 {@code 文件:行号: 行内容} 的列表,前置一行总览
     * @throws ToolException pattern 为空、正则非法、目录不存在
     * @throws IOException   目录遍历失败
     */
    @Override
    public ToolResult invoke(ToolContext ctx, JsonNode input)
            throws ToolException, IOException {
        String rootText = input.path("path").asText(".");
        String patternText = input.path("pattern").asText("");
        if (patternText.isBlank()) {
            throw new ToolException("pattern 不能为空(正则)。");
        }
        // 非法正则是模型的高频失误,PatternSyntaxException 是未检查异常,
        // 不转换会穿透 AgentLoop 炸掉整个回合;转成 ToolException 可让模型自行纠正
        // (审查 round 28 修复)。
        Pattern pattern;
        try {
            pattern = Pattern.compile(patternText);
        } catch (PatternSyntaxException e) {
            throw new ToolException("正则表达式无效: " + patternText + "(" + e.getMessage() + ")");
        }
        Path root = PathSafety.resolveInside(ctx.cwd(), rootText);
        if (!Files.isDirectory(root)) {
            throw new ToolException("目录不存在: " + root);
        }

        StringBuilder content = new StringBuilder();
        int totalMatches = 0;
        int totalFiles = 0;
        int shown = 0;

        List<Path> files;
        try (Stream<Path> walk = PathSafety.containedWalk(ctx.cwd(), root)) {
            // 审查 §2.21(round 490):walk 默认不跟随<b>目录</b>符号链接,但 isRegularFile
            // 会跟随<b>文件</b>链接 —— cwd 内一个指向 /etc/passwd 的软链会被当成普通文件,
            // 随后被读入并回填给模型。而权限门因 readOnly + 起点在 cwd 内自动放行,
            // 等于绕过 PathSafety 读了工作目录之外的内容。这里显式跳过符号链接。
            // R521(notes/430):isSymbolicLink 对 Windows junction 返回 false、walk 又会
            // 下钻 junction,单靠上一行防不住 —— containedWalk 内部已做子树锚定。
            files = walk.filter(p -> !Files.isSymbolicLink(p)).filter(Files::isRegularFile)
                    .filter(p -> safeSize(p) <= MAX_FILE_BYTES)
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .toList();
        } catch (java.io.UncheckedIOException e) {
            // walk 是惰性遍历:某个子目录不可读 / 坏符号链接会在终端操作(.toList())时抛
            // UncheckedIOException —— 这是 RuntimeException 而非 IOException,不捕获会穿透
            // 工具 invoke 契约直接炸掉 AgentLoop 的整个回合。转成可读的 ToolException,
            // 让模型明白是哪个目录有问题、下次换个起点。
            throw new ToolException("无法完整遍历目录(存在不可读子目录或符号链接): " + root
                    + " (" + e.getCause() + ")", e);
        }
        for (Path file : files) {
            boolean fileMatched = false;
            try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                String line;
                int lineNo = 0;
                while ((line = reader.readLine()) != null) {
                    lineNo++;
                    Matcher matcher = pattern.matcher(line);
                    if (matcher.find()) {
                        totalMatches++;
                        fileMatched = true;
                        if (shown < MAX_RESULTS) {
                            content.append(root.relativize(file).toString().replace('\\', '/'))
                                    .append(':').append(lineNo).append(": ")
                                    .append(clip(line)).append('\n');
                            shown++;
                        }
                    }
                }
            } catch (IOException ignored) {
                // 单文件读取失败(编码/权限)跳过,不中断整个搜索
            }
            if (fileMatched) {
                totalFiles++;
            }
        }

        if (totalMatches == 0) {
            return ToolResult.of("(无匹配: /" + patternText + "/ 于 " + rootText + ")");
        }
        String head = "匹配 " + totalFiles + " 个文件 / " + totalMatches + " 行(/"
                + patternText + "/):\n";
        if (totalMatches > shown) {
            content.append("…(仅显示前 ").append(shown).append(" 行)");
        }
        return ToolResult.of(head + content);
    }

    /**
     * 安全地取文件大小;取不到时返回 {@link Long#MAX_VALUE}(而不是 0),
     * 让调用方的"超过阈值则跳过"判定把它当作超大文件排除掉 —— 取不到大小通常意味着
     * 权限受限或是特殊文件,宁可跳过也不要冒险逐行扫描。
     *
     * @param p 目标文件
     * @return 文件字节数,取不到时返回 {@link Long#MAX_VALUE}
     */
    private static long safeSize(Path p) {
        try {
            return Files.size(p);
        } catch (IOException e) {
            return Long.MAX_VALUE;
        }
    }

    /**
     * 裁剪过长的行:一行几万字符(压缩后的 JS、base64 资源)会挤占整个上下文预算,
     * 而命中位置附近的几十个字符通常已足够判断要不要 Read 该文件。
     *
     * @param line 原始行
     * @return 不超过 {@link #MAX_LINE_CHARS} 个字符的行(截断时以 "…" 收尾)
     */
    private static String clip(String line) {
        // R542(P2-4)：走安全截断，不把代理对劈成半个
        return line.length() <= MAX_LINE_CHARS ? line
                : TruncateService.safeCut(line, MAX_LINE_CHARS) + "…";
    }
}
