package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * ToolSearch 工具(FR-18 / notes/30,A3):帮模型在大量注册工具(内置 + MCP)里按
 * 名称/描述子串检索(大小写不敏感)。只读,自动放行。
 *
 * 范围克制(notes/30 D4):工具规模 &lt;100 时全量 schema 仍每次发送,ToolSearch 只是
 * 辅助检索;deferred/延迟加载与 list_changed 动态刷新留作规模升级路径,不做。
 */
public final class ToolSearchTool implements Tool {

    public static final String NAME = "ToolSearch";

    private final ToolRegistry registry;

    public ToolSearchTool(ToolRegistry registry) {
        this.registry = registry;
    }

    @Override
    public ToolSpec spec() {
        ObjectNode properties = JsonNodeFactory.instance.objectNode();
        properties.putObject("query").put("type", "string")
                .put("description", "要查找的工具能力关键词,如 \"search\"、\"database\"(匹配工具名与描述)");
        ObjectNode parameters = JsonNodeFactory.instance.objectNode();
        parameters.put("type", "object");
        parameters.set("properties", properties);
        parameters.putArray("required").add("query");
        return new ToolSpec(NAME,
                "在全部可用工具(内置与 MCP)中按名称/描述检索匹配的工具,返回名称与用途清单;"
                        + "工具多记不住名字时先用它找。",
                parameters, true, false); // 只读 → 自动放行
    }

    @Override
    public ToolResult invoke(ToolContext ctx, JsonNode input) {
        String query = input.path("query").asText("").strip();
        if (query.isEmpty()) {
            return ToolResult.of("query 不能为空。可用工具:\n" + describeAll());
        }
        String q = query.toLowerCase(Locale.ROOT);
        List<String> hits = new ArrayList<>();
        for (Tool tool : registry.all()) {
            ToolSpec spec = tool.spec();
            String haystack = (spec.name() + " " + spec.description()).toLowerCase(Locale.ROOT);
            if (haystack.contains(q)) {
                hits.add("- " + spec.name() + " — " + firstLine(spec.description()) + sourceOf(spec.name()));
            }
        }
        if (hits.isEmpty()) {
            return ToolResult.of("未找到匹配 \"" + query + "\" 的工具。全部可用工具:\n" + describeAll());
        }
        StringBuilder sb = new StringBuilder("匹配 \"").append(query).append("\" 的工具:\n");
        for (String hit : hits) {
            sb.append(hit).append('\n');
        }
        return ToolResult.of(sb.toString());
    }

    /** 来源标注:MCP 包装工具名 = server 前缀 + "_" + 工具名(内置工具名无下划线)。 */
    private static String sourceOf(String name) {
        return name.contains("_") ? "  [MCP " + name.substring(0, name.indexOf('_')) + "]" : "  [内置]";
    }

    private static String firstLine(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        String first = text.strip().split("\n", 2)[0];
        return first.length() > 80 ? first.substring(0, 80) + "…" : first;
    }

    private String describeAll() {
        StringBuilder sb = new StringBuilder();
        for (Tool tool : registry.all()) {
            ToolSpec spec = tool.spec();
            sb.append("- ").append(spec.name()).append(" — ").append(firstLine(spec.description()))
                    .append(sourceOf(spec.name())).append('\n');
        }
        return sb.toString();
    }
}
