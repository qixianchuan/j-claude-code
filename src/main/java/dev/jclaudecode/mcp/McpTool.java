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
        return sanitizedServerName(serverName) + "_" + toolName;
    }

    /**
     * server 名净化:非法字符替换为 '_',截断到 40 字符(全名 128 上限的余量留给 toolName)。
     * 全部非法时回退 "mcp"。净化只影响注册名,错误信息等场景仍用原始名。
     */
    public static String sanitizedServerName(String serverName) {
        String s = serverName == null ? "" : serverName;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length() && sb.length() < 40; i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '_' || c == '-';
            sb.append(ok ? c : '_');
        }
        return sb.length() == 0 ? "mcp" : sb.toString();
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