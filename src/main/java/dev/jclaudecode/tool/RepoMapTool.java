package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * RepoMap 工具(FR-15 / notes/06 §1 aider 学习):
 * 生成仓库结构图——用正则提取 Java 类/接口/方法签名,按文件组织输出,
 * 让模型"知道去哪找"而非盲目读文件。
 *
 * 实现说明:
 * - v0.2 用 Grep 近似提取(零依赖);v0.3+ 换 tree-sitter-java 精确提取 def/ref
 * - 输出只含签名+行号,省略方法体,token 预算可控
 * - 有 chat_files 时 repo-map 占 1/8;无文件时可占 8 倍(参照 aider map_mul_no_files)
 */
public final class RepoMapTool implements Tool {

    public static final String NAME = "RepoMap";

    /** 简单提取:类/接口/枚举/record 定义 + public/private/protected 方法签名 */
    private static final Pattern DEF_PATTERN = Pattern.compile(
            "^\\s*(?:public|private|protected|static|final|abstract|sealed|non-sealed|\\s)*" +
            "(?:class|interface|enum|record)\\s+(\\S+)" +
            "|^\\s*(?:public|private|protected|static|final|abstract|synchronized|native|\\s)*" +
            "(?:<[^>]+>\\s+)?\\S+\\s+(\\w+)\\s*\\([^)]*\\)",
            Pattern.MULTILINE
    );

    private static final int MAX_SYMBOLS = 200;

    @Override
    public ToolSpec spec() {
        ObjectNode properties = JsonNodeFactory.instance.objectNode();
        properties.putObject("path").put("type", "string")
                .put("description", "起始目录(相对工作目录,默认 \".\")");
        properties.putObject("max_tokens").put("type", "integer")
                .put("description", "输出 token 预算(默认 1024);超出则截断");

        ObjectNode parameters = JsonNodeFactory.instance.objectNode();
        parameters.put("type", "object");
        parameters.set("properties", properties);
        parameters.putArray("required");
        return new ToolSpec(NAME,
                "生成仓库结构图:列出文件中的类/方法签名与行号,省略函数体。" +
                "帮你知道去哪找代码,比盲目读文件高效。" +
                "有需要再用 Read/Grep 深入查看特定文件。",
                parameters, true, false);
    }

    @Override
    public ToolResult invoke(ToolContext ctx, JsonNode input) throws ToolException, IOException {
        String rootText = input.path("path").asText(".");
        Path root = PathSafety.resolveInside(ctx.cwd(), rootText);
        if (!Files.isDirectory(root)) {
            throw new ToolException("目录不存在: " + root);
        }

        // 收集所有 Java 文件
        List<Path> javaFiles = new ArrayList<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (file.toString().endsWith(".java")) {
                    javaFiles.add(file);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                String name = dir.getFileName() != null ? dir.getFileName().toString() : "";
                if (name.equals(".git") || name.equals("target") || name.equals("node_modules")) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }
        });

        if (javaFiles.isEmpty()) {
            return ToolResult.of("(未找到 Java 文件)");
        }

        // 按修改时间降序排序(参照 aider:最重要的文件排前面)
        javaFiles.sort(Comparator.comparing((Path p) -> {
            try { return Files.getLastModifiedTime(p).toMillis(); }
            catch (IOException e) { return 0L; }
        }).reversed());

        // 为每个文件提取符号
        Map<String, List<String>> fileSymbols = new LinkedHashMap<>();
        for (Path file : javaFiles) {
            String rel = root.relativize(file).toString().replace('\\', '/');
            List<String> symbols = extractSymbols(file);
            if (!symbols.isEmpty()) {
                fileSymbols.put(rel, symbols);
            }
        }

        // 构建输出
        StringBuilder out = new StringBuilder();
        int symbolCount = 0;
        for (var entry : fileSymbols.entrySet()) {
            if (symbolCount >= MAX_SYMBOLS) {
                out.append("\n…(符号数超限 ").append(MAX_SYMBOLS).append(",已截断)");
                break;
            }
            out.append(entry.getKey()).append(":\n");
            for (String symbol : entry.getValue()) {
                if (symbolCount >= MAX_SYMBOLS) break;
                out.append("  ").append(symbol).append("\n");
                symbolCount++;
            }
            out.append("\n");
        }

        TruncateService.Result result = TruncateService.truncate(out.toString(), 0);
        return ToolResult.of(result.content());
    }

    /** 用正则提取 Java 文件中的类/方法签名(带行号) */
    private static List<String> extractSymbols(Path file) {
        try {
            String content = Files.readString(file, StandardCharsets.UTF_8);
            String[] lines = content.split("\\n");
            List<String> symbols = new ArrayList<>();

            for (int i = 0; i < lines.length; i++) {
                String line = lines[i].strip();
                // 类/接口/枚举/record 定义
                if (line.matches(".*(?:class|interface|enum|record)\\s+\\S+.*")) {
                    // 提取类名部分(去掉修饰符)
                    String sig = line.replaceAll("^(public|private|protected|static|final|abstract|sealed|non-sealed|\\s)*", "").strip();
                    // 截断 extends/implements 后面的部分(如果有)
                    sig = sig.replaceAll("\\s+(extends|implements)\\s+.*", "").strip();
                    if (sig.length() > 120) sig = sig.substring(0, 120) + "…";
                    symbols.add("L" + (i + 1) + ": " + sig);
                }
                // 方法签名(简化:包含括号且不是空行)
                else if (line.matches(".*\\w+\\s*\\([^)]*\\).*") && !line.startsWith("//") && !line.startsWith("*")) {
                    // 只取方法签名行(去掉方法体开头的 { )
                    if (line.contains("{") || (i + 1 < lines.length && lines[i + 1].strip().startsWith("{"))) {
                        String sig = line.replaceAll("\\{.*$", "").strip();
                        if (sig.length() > 120) sig = sig.substring(0, 120) + "…";
                        if (!sig.isEmpty() && !sig.startsWith("//") && !sig.startsWith("/*")) {
                            symbols.add("L" + (i + 1) + ": " + sig);
                        }
                    }
                }
            }
            return symbols;
        } catch (IOException e) {
            return List.of();
        }
    }
}
