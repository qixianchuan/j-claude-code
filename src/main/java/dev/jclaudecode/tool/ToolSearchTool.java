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
 *
 * 设计取舍:
 * - 检索范围是"工具名 + 描述"的子串包含(大小写不敏感),不做分词与语义匹配:
 *   零依赖、结果可预测,模型用错关键词时能立刻看到全部清单自行纠正;
 * - 命中为空时把全部工具清单回出去(而不是只说"没找到"):这才是让模型继续工作的信息;
 * - 持有 {@link ToolRegistry} 引用而非快照:MCP 工具动态注册后立刻可被检索到。
 */
public final class ToolSearchTool implements Tool {

    public static final String NAME = "ToolSearch";

    private final ToolRegistry registry;

    /**
     * @param registry 工具注册表(内置 + MCP);本工具检索它的当前内容
     */
    public ToolSearchTool(ToolRegistry registry) {
        this.registry = registry;
    }

    /**
     * @return 本工具的契约:必填 {@code query};readOnly=true、destructive=false
     *         (检索不产生任何副作用,权限门自动放行)
     */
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

    /**
     * 按关键词检索可用工具。
     *
     * <p>边界行为:{@code query} 为空或无任何命中时,回出全部工具清单
     * (提示模型换个说法或直接使用),而不是抛错 —— 检索失败不该中断任务。
     * 本工具不读 cwd、不碰文件系统,{@code ctx} 未使用。
     *
     * @param ctx   工具上下文(本工具不使用)
     * @param input 模型入参:{@code query} 关键词
     * @return 命中清单({@code - 名称 — 用途 [来源]}),或全部工具清单
     */
    @Override
    public ToolResult invoke(ToolContext ctx, JsonNode input) {
        String query = input.path("query").asText("").strip();
        int totalTools = registry.all().size(); // notes/51 D1/D2:工具总数
        if (query.isEmpty()) {
            return ToolResult.of("query 不能为空。用法:输入关键词搜索工具能力(如 'search'、'database')\n可用工具:\n" + describeAll()
                    + "\n共 " + totalTools + " 个工具可用");
        }
        String q = query.toLowerCase(Locale.ROOT);

        // 按匹配度分级收集(notes/38 D1):name 精确匹配→名称包含→描述包含
        List<String> exact = new ArrayList<>();
        List<String> nameHit = new ArrayList<>();
        List<String> descHit = new ArrayList<>();
        for (Tool tool : registry.all()) {
            ToolSpec spec = tool.spec();
            String nameLower = spec.name().toLowerCase(Locale.ROOT);
            String haystack = (spec.name() + " " + spec.description()).toLowerCase(Locale.ROOT);
            if (!haystack.contains(q)) {
                continue;
            }
            String formatted = "- " + spec.name() + " — " + firstLine(spec.description()) + sourceOf(spec.name());
            if (nameLower.equals(q)) {
                exact.add(formatted);      // 精确匹配(最高优先)
            } else if (nameLower.contains(q)) {
                nameHit.add(formatted);    // 名称包含
            } else {
                descHit.add(formatted);    // 仅描述包含(最低优先)
            }
        }

        if (exact.isEmpty() && nameHit.isEmpty() && descHit.isEmpty()) {
            return ToolResult.of("未找到匹配 \"" + query + "\" 的工具。全部可用工具:\n" + describeAll()
                    + "\n共 " + totalTools + " 个工具可用"
                    + "\n建议:尝试更短的关键词或拆分为多个搜索(notes/168 D1)");
        }
        // 同级别内按工具名字母序(notes/89 D1):保证输出稳定可预测
        exact.sort(String::compareTo);
        nameHit.sort(String::compareTo);
        descHit.sort(String::compareTo);
        int matched = exact.size() + nameHit.size() + descHit.size();
        StringBuilder sb = new StringBuilder("匹配 \"").append(query).append("\" 的工具:\n");
        for (String hit : exact)  sb.append(hit).append('\n');
        for (String hit : nameHit) sb.append(hit).append('\n');
        for (String hit : descHit) sb.append(hit).append('\n');
        sb.append("匹配 ").append(matched).append("/").append(totalTools).append(" 个工具");
        return ToolResult.of(sb.toString());
    }

    /**
     * 来源标注:MCP 包装工具名 = server 前缀 + "_" + 工具名(内置工具名无下划线)。
     *
     * <p>让模型一眼看出"这个工具来自哪个 MCP server",既方便它选,也避免把 MCP 工具
     * 误当成内置工具调用。
     *
     * @param name 工具名
     * @return 形如 {@code "  [MCP github]"} 或 {@code "  [内置]"} 的后缀
     */
    private static String sourceOf(String name) {
        return name.contains("_") ? "  [MCP " + name.substring(0, name.indexOf('_')) + "]" : "  [内置]";
    }

    /**
     * 取描述的首行并限长:清单里每条只占一行,长描述会挤掉其它工具,
     * 模型真要用时会再看到完整 description。
     *
     * @param text 描述文本,可为 null
     * @return 首行(截断到 80 字符);空输入返回空串
     */
    private static String firstLine(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        String first = text.strip().split("\n", 2)[0];
        return first.length() > 80 ? dev.jclaudecode.tool.TruncateService.safeCut(first, 80) + "…" : first;
    }

    /**
     * 列出注册表中全部工具(名称 + 首行用途 + 来源),按注册顺序。
     *
     * @return 每行一条工具的清单文本
     */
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
