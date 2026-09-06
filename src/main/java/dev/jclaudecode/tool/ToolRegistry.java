package dev.jclaudecode.tool;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 工具注册表(ADR-003):登记内置工具,统一取 spec 列表(发给 Provider)与按名取执行器。
 */
public final class ToolRegistry {

    private final Map<String, Tool> tools = new LinkedHashMap<>();

    public void register(Tool tool) {
        tools.put(tool.spec().name(), tool);
    }

    public Tool get(String name) {
        return tools.get(name);
    }

    public List<ToolSpec> specs() {
        return tools.values().stream().map(Tool::spec).toList();
    }

    /** 全部已注册工具(内置 + MCP;ToolSearch 检索用,FR-18/notes/30)。 */
    public List<Tool> all() {
        return List.copyOf(tools.values());
    }
}
