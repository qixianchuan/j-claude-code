package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Glob 工具(FR-14 / ADR-003):按模式在目录树下找文件(只读)。
 *
 * 设计取舍:
 * - 输出按<b>文件名</b>({@code getFileName()})排序,而不是按完整路径:同一目录下的条目
 *   聚在一起更接近 {@code ls} 的直觉;跨目录时顺序是"同深度里按名字排"而非字典序路径。
 * - 匹配对象是"相对起始目录的相对路径"({@code root.relativize(file)}),所以模式必须带
 *   递归通配符(两个星号加斜杠)才能跨层,裸 {@code *.java} 只命中起始目录这一层。
 * - 先全量命中再截断到 {@link #MAX_RESULTS} 条,并如实报出总数,避免模型误以为"只有这些文件"。
 *
 * 协作:{@link PathSafety} 限制搜索起点在 cwd 内;本工具 readOnly=true,
 * 路径在 cwd 内时 {@link PermissionGate} 自动放行。
 */
public final class GlobTool implements Tool {

    public static final String NAME = "Glob";
    /** 最多输出多少条路径;超出仍统计总数并标注"仅显示前 N 个"。 */
    private static final int MAX_RESULTS = 200;

    /**
     * @return 本工具的契约:必填 {@code pattern},可选 {@code path}(默认 ".");
     *         readOnly=true、destructive=false
     */
    @Override
    public ToolSpec spec() {
        ObjectNode properties = JsonNodeFactory.instance.objectNode();
        properties.putObject("path").put("type", "string")
                .put("description", "起始目录(相对工作目录,默认 \".\")");
        properties.putObject("pattern").put("type", "string")
                .put("description", "glob 模式,如 **/*.java、src/**/*.ts");

        ObjectNode parameters = JsonNodeFactory.instance.objectNode();
        parameters.put("type", "object");
        parameters.set("properties", properties);
        parameters.putArray("required").add("pattern");
        return new ToolSpec(NAME,
                "按 glob 模式查找文件(返回相对路径列表)。",
                parameters, true, false);
    }

    /**
     * 在起始目录下按 glob 模式查找文件,输出相对路径列表(路径分隔符统一为 '/')。
     *
     * <p>前置条件:{@code pattern} 非空白;起始目录必须存在且位于 cwd 内。
     *
     * <p>边界行为:无匹配时返回"(无匹配文件…)"而不是空串(空结果会让模型以为工具坏了);
     * 命中数超过 {@link #MAX_RESULTS} 时只输出前 {@link #MAX_RESULTS} 条并附总数;
     * 模式本身非法(如括号不配对)转成可读的 {@link ToolException} 而非让未检查异常穿透。
     *
     * @param ctx   工具上下文,提供工作目录
     * @param input 模型入参:{@code pattern}(必填)、{@code path}(可选,默认 ".")
     * @return 换行分隔的相对路径列表
     * @throws ToolException pattern 为空、目录不存在、glob 表达式非法
     * @throws IOException   目录遍历失败
     */
    @Override
    public ToolResult invoke(ToolContext ctx, JsonNode input)
            throws ToolException, IOException {
        String rootText = input.path("path").asText(".");
        String pattern = input.path("pattern").asText("");
        if (pattern.isBlank()) {
            throw new ToolException("pattern 不能为空(如 **/*.java)。");
        }
        Path root = PathSafety.resolveInside(ctx.cwd(), rootText);
        if (!Files.isDirectory(root)) {
            throw new ToolException("目录不存在: " + root);
        }

        // 同 GrepTool:非法 glob 抛未检查异常,转成可读的 ToolException(审查 round 28 修复)
        PathMatcher matcher;
        try {
            matcher = FileSystems.getDefault().getPathMatcher("glob:" + pattern);
        } catch (IllegalArgumentException e) {
            throw new ToolException("glob 表达式无效: " + pattern + "(" + e.getMessage() + ")");
        }
        StringBuilder content = new StringBuilder();
        // total 与 shown 分开记:先按文件名排序全量扫完,才能在截断时如实报出命中总数
        int total = 0;
        int shown = 0;
        List<Path> files;
        try (Stream<Path> walk = Files.walk(root)) {
        // 审查 §2.21(round 490):walk 默认不跟随<b>目录</b>符号链接,但 isRegularFile
        // 会跟随<b>文件</b>链接 —— cwd 内一个指向 /etc/passwd 的软链会被当成普通文件,
        // 随后被读入并回填给模型。而权限门因 readOnly + 起点在 cwd 内自动放行,
        // 等于绕过 PathSafety 读了工作目录之外的内容。这里显式跳过符号链接。
        // R521(notes/430):isSymbolicLink 对 Windows junction 返回 false、walk 又会
        // 下钻 junction,单靠上一行防不住 —— 追加子树锚定过滤器,越界目录整树跳过。
            files = walk.filter(PathSafety.subtreeContainmentFilter(ctx.cwd()))
                    .filter(p -> !Files.isSymbolicLink(p)).filter(Files::isRegularFile)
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
            Path relative = root.relativize(file);
            if (matcher.matches(relative)) {
                total++;
                if (shown < MAX_RESULTS) {
                    content.append(relative.toString().replace('\\', '/')).append('\n');
                    shown++;
                }
            }
        }
        if (total == 0) {
            return ToolResult.of("(无匹配文件: " + pattern + " 于 " + rootText + ")");
        }
        if (total > shown) {
            content.append("…(共 ").append(total).append(" 个,仅显示前 ").append(shown).append(" 个)");
        } else {
            content.append("(共 ").append(total).append(" 个)");
        }
        return ToolResult.of(content.toString());
    }
}
