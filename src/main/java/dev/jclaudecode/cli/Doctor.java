package dev.jclaudecode.cli;

import dev.jclaudecode.JccPaths;
import dev.jclaudecode.tool.SettingsManager;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 环境自检(notes/381,阶段十一 G68)。
 *
 * <p><b>为什么需要它</b>:本仓的失败模式里,"配置没生效"这一类最难自查——
 * 用户按 {@code --help} 配了环境变量但名字写错、把文件放进了不会被读取的目录、
 * 旧布局的设置仍在用而自己不知道、key 存在但端点不通……这些都不会报错,
 * 只表现为"AI 好像不太行"。{@code /doctor} 的作用是把"静默降级"变成可见诊断。
 *
 * <p><b>边界</b>:只读、只报告,不修改任何配置(修配置属于用户决定)。
 * 唯一会出网的是连通性一项,由调用方显式触发(见 {@link #connectivity})。
 *
 * <p><b>安全</b>:key 永不完整输出——只给"前 4 位 + 总长度",
 * 既能确认"配的是哪把钥匙",又不至于把密钥写进终端滚动历史或截图里。
 */
public final class Doctor {

    /** 单项检查的结论级别。 */
    public enum Status {
        /** 正常。 */
        OK("✅"),
        /** 能用但值得注意(如仍在用旧布局、未配单价)。 */
        WARN("⚠️"),
        /** 不能工作,需要用户处理。 */
        FAIL("❌");

        private final String mark;

        Status(String mark) {
            this.mark = mark;
        }

        /** 供终端渲染的标记。 */
        public String mark() {
            return mark;
        }
    }

    /** 一条检查结论。 */
    public record Item(String name, Status status, String detail) {

        /** 单行渲染,如 {@code ✅ 配置根: ...}。 */
        public String line() {
            return status.mark() + " " + name + ": " + detail;
        }
    }

    private Doctor() {
    }

    // ---------- 纯函数部分(可单测,不碰磁盘) ----------

    /**
     * 掩码显示密钥:保留前 4 位与总长度,中间一律不显示。
     *
     * @param key 密钥;null/空白视为未设置
     * @return 如 {@code sk-a…(共 51 字符)};未设置返回 {@code null}
     */
    public static String maskKey(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        String head = key.strip();
        String prefix = head.length() <= 4 ? head : head.substring(0, 4);
        return prefix + "…(共 " + head.length() + " 字符)";
    }

    /**
     * 检查某 provider 所需密钥是否就位。
     *
     * @param provider provider id({@code anthropic} / {@code openai-compatible})
     * @param key      该 provider 对应的密钥值
     */
    public static Item keyCheck(String provider, String key) {
        String envName = requiredKeyName(provider);
        if (envName == null) {
            return new Item("密钥", Status.WARN, "未知 provider,跳过密钥检查");
        }
        if (key == null || key.isBlank()) {
            return new Item("密钥", Status.FAIL, envName + " 未设置——启动会被拒绝");
        }
        return new Item("密钥", Status.OK, envName + " = " + maskKey(key));
    }

    /** provider 对应的密钥环境变量名(与 {@code Providers.validateKeyExists} 同源口径)。 */
    public static String requiredKeyName(String provider) {
        if (provider == null) {
            return null;
        }
        return switch (provider) {
            case "anthropic", "claude" -> "ANTHROPIC_API_KEY";
            case "openai", "openai-compatible" -> "OPENAI_API_KEY";
            default -> null;
        };
    }

    /**
     * 代理检查:打印**生效**的代理(复用 {@code ProxySettings} 的同一条回退链,
     * 不在这里重写一遍优先级——否则"诊断显示的"和"实际用的"会漂移)。
     *
     * @param env 环境变量表(测试可注入;生产传 {@code System.getenv()})
     */
    public static Item proxyCheck(Map<String, String> env) {
        String described = dev.jclaudecode.net.ProxySettings.describe(env);
        return described == null
                ? new Item("代理", Status.OK, "未配置(直连)")
                : new Item("代理", Status.OK, described);
    }

    /** 把若干条结论渲染成多行文本(REPL 用;TUI 取前 N 条压成单行)。 */
    public static String render(List<Item> items) {
        StringBuilder sb = new StringBuilder("环境自检:");
        for (Item item : items) {
            sb.append('\n').append("  ").append(item.line());
        }
        int bad = count(items, Status.FAIL);
        int warn = count(items, Status.WARN);
        sb.append('\n').append("  → ")
                .append(bad == 0 && warn == 0 ? "全部正常" : bad + " 项异常 / " + warn + " 项需注意");
        return sb.toString();
    }

    /** 统计指定级别条数。 */
    public static int count(List<Item> items, Status status) {
        int n = 0;
        for (Item item : items) {
            if (item.status() == status) {
                n++;
            }
        }
        return n;
    }

    // ---------- 需要读盘的部分 ----------

    /** provider 与模型:显示 id、模型名与**来源**(--model / JCC_MODEL / *_MODEL / 内置)。 */
    public static Item providerCheck(dev.jclaudecode.llm.ProviderInfo info, String source) {
        return new Item("模型", Status.OK,
                info.displayName() + "(" + info.id() + ") · " + info.model() + " · 来源:" + source);
    }

    /**
     * 配置根与目录布局:JCC_HOME 是否生效、三类根的实际位置、是否仍在用旧布局。
     *
     * @param cwd       项目目录
     * @param env       环境变量表(测试注入)
     * @param homeIsSet {@code JCC_HOME} 是否设置了非空值
     */
    public static Item layoutCheck(Path cwd, Map<String, String> env, boolean homeIsSet) {
        StringBuilder sb = new StringBuilder();
        sb.append("JCC_HOME ").append(homeIsSet ? "生效" : "未设置(用 user.home)");
        sb.append(" · 配置根 ").append(JccPaths.globalAssetDir());
        sb.append(" · 数据根 ").append(JccPaths.globalDataDir());
        sb.append(" · 项目根 ").append(JccPaths.projectAssetDir(cwd));
        Status status = Status.OK;
        if (JccPaths.usesLegacyProjectLayout(cwd)) {
            status = Status.WARN;
            sb.append(" · 仍在用旧布局 ")
                    .append(JccPaths.legacyProjectSettingsFile(cwd))
                    .append("(建议合并到项目 settings.json;程序不会替你搬)");
        }
        return new Item("配置根", status, sb.toString());
    }

    /**
     * 设置各层:文件位置、是否存在、能否解析、规则条数。
     * 破 JSON 只影响该层(与运行时同口径),这里如实报出来。
     */
    public static Item settingsCheck(Path cwd) {
        StringBuilder sb = new StringBuilder();
        Status status = Status.OK;
        for (Path file : new Path[]{JccPaths.globalSettingsForRead(), JccPaths.projectSettingsForRead(cwd)}) {
            sb.append(sb.length() > 0 ? " · " : "").append(file);
            if (!Files.isRegularFile(file)) {
                sb.append("(不存在)");
                continue;
            }
            try {
                // R544(P2-9)：只为拿长度不要整读 —— 该文件可被 symlink/写成大文件，
                // 而 /doctor 是用户随手跑的诊断命令（与 B 批 RepoMapTool 体积阈值同族）。
                long bytes = Files.size(file);
                sb.append("(存在, ").append(bytes).append(" 字节)");
            } catch (Exception e) {
                status = Status.WARN;
                sb.append("(读取失败: ").append(e.getMessage()).append(")");
            }
        }
        SettingsManager.PermissionSettings perms = SettingsManager.load(cwd);
        sb.append(" · 规则 allow=").append(perms.allow().size())
                .append(" deny=").append(perms.deny().size());
        return new Item("设置", status, sb.toString());
    }

    /** hooks 三层事件的规则条数(与实际加载同源;R488:未信任的项目层 hooks 会显式标注)。 */
    public static Item hooksCheck(Path cwd) {
        return hooksCheck(cwd, System.getenv());
    }

    /**
     * 可注入环境变量表的版本(第 17 批 §2.26,11-01 复审 §5.5):
     * {@code JCC_TRUST_PROJECT_HOOKS} 从 {@code env} 读(不再直读 {@code System.getenv()}),
     * 且加载 hooks 与信任裁决用同一份 {@code env} 快照 —— 测试可直接注入 Map 断言信任开关,
     * 生产路径 {@code Cli.doctorItems} 也传同一份 {@code env}。
     *
     * @param cwd 项目目录
     * @param env 环境变量表;{@code null} 按空表处理
     */
    public static Item hooksCheck(Path cwd, Map<String, String> env) {
        Map<String, String> safeEnv = env == null ? Map.of() : env;
        SettingsManager.HooksSettings hooks = SettingsManager.loadHooks(cwd, safeEnv);
        int total = hooks.preToolUse().size() + hooks.postToolUse().size() + hooks.stop().size();
        String detail = "PreToolUse=" + hooks.preToolUse().size()
                + " PostToolUse=" + hooks.postToolUse().size()
                + " Stop=" + hooks.stop().size();
        // R488:项目层声明了 hooks 但未信任时,上面加载到的条数不含它——不标注的话
        // 用户会以为"我配的 hook 没生效",而真正原因是信任门在拦
        Path projectFile = dev.jclaudecode.JccPaths.projectSettingsForRead(cwd);
        boolean untrusted = !SettingsManager.projectHooksAllowed(projectFile,
                dev.jclaudecode.tool.ProjectTrust.trustFile(),
                dev.jclaudecode.tool.ProjectTrust.parseTrustFlag(
                        safeEnv.get("JCC_TRUST_PROJECT_HOOKS")));
        if (untrusted) {
            return new Item("hooks", Status.WARN, detail
                    + " · 项目层 hooks 未信任已跳过(/trust-hooks 授权)");
        }
        return total == 0
                ? new Item("hooks", Status.OK, "未配置")
                : new Item("hooks", Status.OK, detail);
    }

    /**
     * 扩展清单:技能的加载位置经常被用户放错(notes/379 之前项目层有两套前缀),
     * 这里把两个层各自能读到多少清单列出来。
     */
    public static Item extensionCheck(Path cwd) {
        int skills = Skills.loadSkills(cwd).size();
        int commands = Skills.loadCommands(cwd).size();
        int roles = AgentRoles.load(cwd).size();
        Status status = skills == 0 && commands == 0 ? Status.WARN : Status.OK;
        String detail = "技能=" + skills + " 命令=" + commands + " 角色=" + roles
                + " · 扫描 " + JccPaths.globalAssetDir() + " 与 " + JccPaths.projectAssetDir(cwd);
        long untrustedPrompts = dev.jclaudecode.tool.ProjectTrust.projectPromptFiles(cwd).stream()
                .filter(f -> !dev.jclaudecode.tool.ProjectTrust.isPromptFileTrusted(f)).count();
        if (untrustedPrompts > 0) {
            detail += " · 项目提示词 " + untrustedPrompts + " 个未信任已跳过(/trust-prompts 授权)";
        }
        return new Item("扩展", status, detail);
    }

    /** MCP:配置里声明了几个 server、当前连上了几个。 */
    public static Item mcpCheck(Path cwd, int connectedCount) {
        List<dev.jclaudecode.mcp.McpConfig.Server> declared;
        try {
            declared = dev.jclaudecode.mcp.McpConfig.loadServersUntrusted(cwd);
        } catch (RuntimeException e) {
            return new Item("MCP", Status.WARN, "配置解析失败: " + e.getMessage());
        }
        if (declared.isEmpty()) {
            return new Item("MCP", Status.OK, "未配置(" + dev.jclaudecode.tool.ProjectTrust.MCP_FILE_NAME + ")");
        }
        // R489:与 hooks 同款——未信任时 loadServers 返回空,不标注的话用户会以为
        // "我的 MCP server 没生效",而真因是信任门在拦(这正是本门最容易误伤的地方)
        List<dev.jclaudecode.mcp.McpConfig.Server> allowed;
        try {
            allowed = dev.jclaudecode.mcp.McpConfig.loadServers(cwd);
        } catch (RuntimeException e) {
            allowed = List.of();
        }
        if (allowed.isEmpty()) {
            return new Item("MCP", Status.WARN, "声明 " + declared.size()
                    + " 个,全部未授权已跳过启动(/trust-mcp 授权)");
        }
        Status status = connectedCount < allowed.size() ? Status.WARN : Status.OK;
        return new Item("MCP", status, "声明 " + declared.size() + " 个,已授权 " + allowed.size()
                + " 个,已连接 " + connectedCount + " 个");
    }

    /** 会话:本项目会话目录键与既有会话数(旧布局会话一并计入)。 */
    public static Item sessionsCheck(Path cwd) {
        try {
            int n = dev.jclaudecode.session.Session.listSessions(cwd).size();
            return new Item("会话", Status.OK, "项目键 " + dev.jclaudecode.session.Session.projectKey(cwd)
                    + " · 可恢复会话 " + n + " 个");
        } catch (Exception e) {
            return new Item("会话", Status.WARN, "会话目录不可读: " + e.getMessage());
        }
    }

    /**
     * 端点连通性:拉一次模型列表。**会出网**,由调用方显式触发。
     *
     * @param baseUrl        端点根
     * @param apiKey         密钥
     * @param anthropicStyle 是否 Anthropic 方言
     */
    public static Item connectivity(String baseUrl, String apiKey, boolean anthropicStyle) {
        try {
            List<String> ids = dev.jclaudecode.llm.ModelDiscovery.list(baseUrl, apiKey, anthropicStyle);
            if (ids.isEmpty()) {
                return new Item("连通性", Status.WARN, "端点可达但未返回模型列表(" + baseUrl + ")");
            }
            return new Item("连通性", Status.OK, "端点可达,返回 " + ids.size() + " 个模型(" + baseUrl + ")");
        } catch (Exception e) {
            return new Item("连通性", Status.FAIL,
                    "拉取模型列表失败: " + e.getClass().getSimpleName()
                            + (e.getMessage() == null ? "" : " " + e.getMessage()));
        }
    }
}
