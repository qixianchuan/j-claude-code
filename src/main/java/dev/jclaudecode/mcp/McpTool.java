package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import dev.jclaudecode.tool.Tool;
import dev.jclaudecode.tool.ToolContext;
import dev.jclaudecode.tool.ToolException;
import dev.jclaudecode.tool.ToolResult;
import dev.jclaudecode.tool.ToolSpec;

import java.io.IOException;

/**
 * MCP 工具适配器(notes/15 §4/§6):把服务端的一个工具包装成本项目的 {@link Tool}。
 *
 * <p>设计取舍:
 * <ul>
 *   <li><b>工具名 = {@code <server>_<tool>}</b>:MCP 工具名只在单个 server 内唯一,
 *       多个 server 可能暴露同名工具,加 server 前缀可防冲突、也便于模型分辨来源。</li>
 *   <li><b>parameters 透传 inputSchema</b>:不做转换,让 server 自己定义参数形态。</li>
 *   <li><b>readOnly=false → 权限门默认 ASK</b>:MCP 工具是外部能力、副作用不可知,
 *       官方安全要求调用前取得用户同意;宁可多问一次,也不静默执行。</li>
 *   <li><b>描述视为不可信</b>:原文透传,但按"提示词注入"对待——它只用于展示/供模型参考,
 *       不参与任何权限决策。</li>
 * </ul>
 */
public final class McpTool implements Tool {

    /**
     * 注册名统一入口(审查 P2 修复):{@code <server>_<tool>} 会作为工具名直接发给模型 API,
     * 而 Anthropic 要求工具名匹配 {@code [a-zA-Z0-9_-]{1,128}}。{@code .mcp.json} 的 server
     * 键名是仓库作者随手写的(可能含空格/中文/点),不净化会让每轮请求 400 且不可重试。
     * 注册({@link #McpTool})与移除({@code Cli.connectMcp} 的 onToolsChanged 回调)
     * 必须都用本函数,保证键一致。
     *
     * @param serverName 配置里的 server 键名(原始)
     * @param toolName server 声明的工具名(原始)
     * @return 净化后的注册名
     */
    public static String registeredToolName(String serverName, String toolName) {
        // R543(P1-1)：净化此前只做了一半 —— server 名净化并截到 40，toolName 却原样拼接
        // 且无总长上限，而上面注释自己写着“不净化会让每轮请求 400 且不可重试”。
        // 现实里 server 声明的工具名常含 . / 空格 / 中文 / :（如 `GitHub: Create Issue`），
        // 一旦接入这种 server 就是每轮 400；OpenAI 侧网关多宽容，于是表现为
        // “同一个 server 在 OpenAI 能用、在 Claude 全线崩”，极难定位。
        String server = sanitizedServerName(serverName);
        int budget = MAX_REGISTERED_NAME - server.length() - 1;
        if (budget < 1) {
            budget = 1;
        }
        String tool = sanitizeIdentifier(
                toolName == null || toolName.isBlank() ? "unnamed" : toolName, budget, "tool");
        return server + "_" + tool;
    }

    /** Anthropic 对工具名的硬上限（{@code [a-zA-Z0-9_-]{1,128}}）。 */
    static final int MAX_REGISTERED_NAME = 128;

    /**
     * server 名净化:非法字符替换为 '_',截断到 40 字符(全名 128 上限的余量留给 toolName)。
     * 全部非法时回退 "mcp"。净化只影响注册名,错误信息等场景仍用原始名。
     */
    public static String sanitizedServerName(String serverName) {
        return sanitizeIdentifier(serverName, 40, "mcp");
    }

    /** 标识符净化器唯一实现：非法字符转 '_'、截到 maxLen、全非法回退 fallback。 */
    private static String sanitizeIdentifier(String raw, int maxLen, String fallback) {
        String s = raw == null ? "" : raw;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length() && sb.length() < maxLen; i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '_' || c == '-';
            sb.append(ok ? c : '_');
        }
        return sb.length() == 0 ? fallback : sb.toString();
    }

    private final McpClient client;
    private final String toolName;
    private final ToolSpec spec;

    /**
     * 为一个 MCP 工具生成适配器。工具名与描述在构造期即固定,与 server 清单保持一致。
     *
     * @param client 已握手的 MCP 客户端
     * @param mcpTool 服务端声明的工具规格(名称/描述/inputSchema)
     */
    public McpTool(McpClient client, McpClient.ToolSpec mcpTool) {
        this.client = client;
        this.toolName = mcpTool.name();
        this.spec = new ToolSpec(
                registeredToolName(client.serverName(), toolName),
                mcpTool.description(),
                mcpTool.inputSchema(),
                false, false);
    }

    /** 本工具所属的 MCP server 原始名({@code /doctor} 按 server 去重计数用)。 */
    public String mcpServerName() {
        return client.serverName();
    }

    /**
     * 注册一个 MCP 适配器工具,并在「注册名净化后与他人冲突」时告警。
     *
     * <p><b>为什么必须走这个入口</b>:MCP 工具的注册名 = 净化后的 server 名 + {@code "_"}
     * + 工具名({@link #registeredToolName})。净化会把 {@code .}、空格、中文统一换成
     * {@code '_'},于是 {@code a.b} 与 {@code a_b} 两个 server 必然撞名 —— 后注册的会
     * <b>静默覆盖</b>先注册的,模型只看到一半工具,且没有任何提示。这里在注册前探测
     * 归属 server 并告警。
     *
     * <p><b>为什么放在这个类而不是调用方</b>:R539 复审发现 TUI 侧绕过了这套规则 ——
     * 注销时直接用 {@code server.name() + "_" + tool.name()}(未净化),而注册名是净化的,
     * 两者不等 → {@code tools/list_changed} 刷新后旧工具残留、新工具再注册,工具表出现
     * 重复条目。根因就是「注册/注销/告警」这套规则散在两处各写一遍。收敛到这里之后,
     * 两侧(REPL 与 TUI)只调这一个方法,无法再各写一份。
     *
     * @param tools      目标注册表
     * @param serverName 该工具所属 server 的<b>原始</b>名(未净化)
     * @param tool       待注册的适配器({@link McpTool} / {@link McpResourceTool} / {@link McpPromptTool})
     */
    public static void registerWarnOnCollision(dev.jclaudecode.tool.ToolRegistry tools,
                                               String serverName,
                                               dev.jclaudecode.tool.Tool tool) {
        String prevServer = serverNameOf(tools.get(tool.spec().name()));
        if (prevServer != null) {
            // R543(P3-6)：旧条件排除“同一个 server 内部”碰撞。但 toolName 现在也参与净化，
            // `x.y`/`x_y` 这类同 server 碰撞概率反而上升 —— 不告警就是静默覆盖。
            boolean sameServer = serverName.equals(prevServer);
            System.err.println("[警告] MCP 工具注册名 " + tool.spec().name() + " 发生碰撞"
                    + (sameServer ? "（同一 server \"" + serverName + "\" 内两个工具净化后同名）"
                            : "（server \"" + prevServer + "\" 与 \"" + serverName + "\" 前缀净化后冲突）")
                    + "，后注册的覆盖先注册的；建议在 .mcp.json 或 server 侧改名区分");
        }
        tools.register(tool);
    }

    /**
     * 注销某个 server 名下的一批工具(按<b>净化后</b>的注册名)。
     *
     * <p>与 {@link #registerWarnOnCollision} 配对:注销用的 Key 必须与注册名同源,
     * 否则 {@code tools/list_changed} 刷新会留下幽灵工具。TUI 此前手拼原始名正是栽在这里。
     *
     * @param tools      目标注册表
     * @param serverName 该工具所属 server 的原始名(内部会净化)
     * @param toolName   MCP server 报出的工具名(不净化)
     * @return true 表示确实移除了一个已注册工具
     */
    public static boolean unregister(dev.jclaudecode.tool.ToolRegistry tools,
                                     String serverName, String toolName) {
        return tools.unregister(registeredToolName(serverName, toolName));
    }

    /**
     * 取工具的归属 server 名;非 MCP 适配器返回 null。
     *
     * <p><b>为什么是 public</b>:{@code Cli} 的 {@code /doctor} 与 {@code /mcp} 面板要按 server
     * 归组,同样需要这个映射。R539 收敛时这里先是 private,导致 {@code Cli} 又抄了一份
     * 逐字符相同的实现 —— 正是本次重构要消灭的重复。改为 public 后两侧共用。
     *
     * @param tool 任意工具
     * @return 所属 MCP server 的原始名;非 MCP 适配器(含 null)返回 {@code null}
     */
    public static String serverNameOf(dev.jclaudecode.tool.Tool tool) {
        if (tool == null) {
            return null;
        }
        if (tool instanceof McpTool m) {
            return m.mcpServerName();
        }
        if (tool instanceof McpResourceTool r) {
            return r.mcpServerName();
        }
        if (tool instanceof McpPromptTool p) {
            return p.mcpServerName();
        }
        return null;
    }

    /**
     * 工具规格:名称、描述、参数 schema 与权限标记,构造期固定。
     *
     * @return 本适配器的工具规格
     */
    @Override
    public ToolSpec spec() {
        return spec;
    }

    /**
     * 调用远端 MCP 工具。
     *
     * <p>入参直接透传,不在本地做 schema 校验:真正的权威校验在 server 侧
     * (schema 由它声明),本地重复校验只会与远端行为产生分歧。
     *
     * @param ctx 工具执行上下文(本适配器不使用,由 MCP 客户端承载状态)
     * @param input 工具入参,与 server 声明的 inputSchema 对应
     * @return 工具结果中的文本内容
     * @throws ToolException 远端返回 {@code isError} 或协议层错误
     * @throws IOException 传输故障
     */
    @Override
    public ToolResult invoke(ToolContext ctx, JsonNode input) throws ToolException, IOException {
        try {
            return ToolResult.of(client.callTool(toolName, input));
        } catch (McpProtocolException e) {
            throw new ToolException(e.getMessage());
        } catch (IOException e) {
            // R470:传输故障给可读提示——运行期断线按契约视为终止(Transport),
            // 但"server 已断开"必须让模型看得懂,而不是裸 IOException 炸回合
            throw new ToolException("MCP server '" + client.serverName()
                    + "' 连接失败或已断开(" + e.getMessage()
                    + ")。该 server 的工具在重启会话前不可用;可 /doctor 查看连接状态。");
        }
    }
}