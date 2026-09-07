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
 */
public final class GrepTool implements Tool {

    public static final String NAME = "Grep";
    private static final int MAX_RESULTS = 100;
    private static final long MAX_FILE_BYTES = 4 * 1024 * 1024; // 跳过超大文件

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
        try (Stream<Path> walk = Files.walk(root)) {
            files = walk.filter(Files::isRegularFile)
                    .filter(p -> safeSize(p) <= MAX_FILE_BYTES)
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .toList();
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

    private static long safeSize(Path p) {
        try {
            return Files.size(p);
        } catch (IOException e) {
            return Long.MAX_VALUE;
        }
    }

    private static String clip(String line) {
        return line.length() <= 200 ? line : line.substring(0, 200) + "…";
    }
}
