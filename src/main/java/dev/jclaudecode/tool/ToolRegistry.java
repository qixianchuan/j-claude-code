package dev.jclaudecode.tool;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 工具注册表(ADR-003):登记内置工具,统一取 spec 列表(发给 Provider)与按名取执行器。
 *
 * 设计取舍:
 * - 用 {@link LinkedHashMap} 而非 {@code HashMap}:工具在发给模型的列表里出现顺序
 *   应保持注册顺序,顺序不稳定会让模型输出与缓存命中率产生无谓抖动;
 * - 同名重复注册是"后者覆盖前者"(而不是抛错),这样 MCP 工具可以按需要覆盖内置同名工具;
 * - 审查修复:公开方法全部 {@code synchronized}。此前类注释只约定"启动期登记后只读",
 *   但 MCP 的 {@code onToolsChanged} 回调确实会在运行期(工具执行线程上)register/unregister,
 *   与主循环下一轮的 {@code specs()}/{@code get()} 交错时 {@link LinkedHashMap} 会损坏;
 *   方法级同步让"运行期变更需外部同步"的约定由类自身兜底,方法都是短临界区,无争用风险。
 *
 * 协作:内置工具由初始化流程 register;{@link ToolSearchTool} 通过 {@link #all()}
 * 做能力检索;{@link PermissionGate} 依据 {@link ToolSpec#readOnly()} 等标记裁决。
 */
public final class ToolRegistry {

    /** 工具名 → 工具实例;保持注册顺序。 */
    private final Map<String, Tool> tools = new LinkedHashMap<>();

    /** 注册代数(notes/205 D1,round 268):每次 register 自增;消费者据此失效缓存。 */
    private long version;

    /**
     * 注册代数(notes/205 D1):初始 0,每次 {@link #register} 后 +1。
     *
     * @return 当前代数
     */
    public synchronized long version() {
        return version;
    }

    /**
     * 登记一个工具;已存在同名工具时被覆盖。
     *
     * @param tool 待登记的工具(其 {@link Tool#spec()} 不得返回 null 名称)
     */
    public synchronized void register(Tool tool) {
        tools.put(tool.spec().name(), tool);
        version++;
    }

    /**
     * 按名移除工具(notes/328,轮8:goal 终态后移除 GoalTool,恢复零噪音);
     * 不存在时静默返回 false。
     *
     * @param name 工具名
     * @return 是否确有移除
     */
    public synchronized boolean unregister(String name) {
        boolean removed = tools.remove(name) != null;
        if (removed) {
            version++;
        }
        return removed;
    }

    /**
     * 按名取执行器。
     *
     * @param name 工具名
     * @return 已登记的工具;未登记返回 {@code null}(调用方负责转成给模型的错误提示)
     */
    public synchronized Tool get(String name) {
        return tools.get(name);
    }

    /**
     * 全部工具的契约列表,按注册顺序。
     *
     * @return 不可变的 spec 列表,用于组装发给 Provider 的 tools
     */
    public synchronized List<ToolSpec> specs() {
        return tools.values().stream().map(Tool::spec).toList();
    }

    /**
     * 全部已注册工具(内置 + MCP;ToolSearch 检索用,FR-18/notes/30)。
     *
     * @return 不可变快照:遍历期间注册表被改动也不会抛 {@code ConcurrentModificationException}
     */
    public synchronized List<Tool> all() {
        return List.copyOf(tools.values());
    }
}
