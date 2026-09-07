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
 * 输出按路径排序、默认最多 200 条,超出标注。
 */
public final class GlobTool implements Tool {

    public static final String NAME = "Glob";
    private static final int MAX_RESULTS = 200;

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
        int total = 0;
        int shown = 0;
        try (Stream<Path> walk = Files.walk(root)) {
            List<Path> files = walk.filter(Files::isRegularFile)
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .toList();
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
