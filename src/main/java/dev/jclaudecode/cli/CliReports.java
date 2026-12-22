package dev.jclaudecode.cli;

import dev.jclaudecode.llm.ChatProvider;
import dev.jclaudecode.llm.UsageTracker;
import dev.jclaudecode.mcp.McpClient;
import dev.jclaudecode.mcp.McpTool;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.session.UsageLedger;
import dev.jclaudecode.session.UsageRecord;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.ToolRegistry;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 双端报告/查询纯函数（§2.8 拆分：doctor、/mcp、/audit、/usage、解析兜底）。
 *
 * <p>{@link Cli} 保留同签名委托，供 REPL/TUI 与既有测试继续调用。
 */
final class CliReports {

    private CliReports() {
    }


    /**
     * 环境自检条目(notes/381,阶段十一 G68):{@code /doctor} 的**静态**部分(不出网)。
     * 纯组装、不打印——REPL 渲染多行、TUI 压成单行,两端消费的是同一份事实。
     *
     * @param cwd          项目目录
     * @param provider     当前 provider(取 info 与生效模型名)
     * @param mcpConnected 已连接的 MCP server 数
     */
    public static java.util.List<Doctor.Item> doctorItems(Path cwd, ChatProvider provider, int mcpConnected) {
        java.util.List<Doctor.Item> items = new java.util.ArrayList<>();
        var info = provider.info();
        boolean anthropic = Cli.isAnthropicProvider();
        String providerModel = System.getenv(anthropic ? "ANTHROPIC_MODEL" : "OPENAI_MODEL");
        items.add(Doctor.providerCheck(info, dev.jclaudecode.llm.Providers.sourceOf(
                info.model(), System.getenv("JCC_MODEL"), providerModel)));
        String keyName = Doctor.requiredKeyName(info.id());
        items.add(Doctor.keyCheck(info.id(), keyName == null ? null : System.getenv(keyName)));
        java.util.Map<String, String> env = System.getenv();
        String home = env.get("JCC_HOME");
        items.add(Doctor.layoutCheck(cwd, env, home != null && !home.isBlank()));
        items.add(Doctor.settingsCheck(cwd));
        items.add(Doctor.hooksCheck(cwd, env));
        items.add(Doctor.extensionCheck(cwd));
        items.add(Doctor.mcpCheck(cwd, mcpConnected));
        items.add(Doctor.sessionsCheck(cwd));
        items.add(Doctor.proxyCheck(env));
        return items;
    }

    /**
     * 已连接的 MCP server 数(notes/381,{@code /doctor} 用):按适配器类型判认、
     * 以 server 原始名去重计数。
     *
     * <p>审查修复:此前按 "{@code mcp__}" 前缀匹配工具名,而 MCP 工具的实际命名是
     * {@code <server>_<tool>}(无 mcp__ 前缀,{@code McpResourceTool} 注释已明确),
     * 导致计数恒为 0。改为遍历注册表里的工具实例、按适配器类型取出 server 名——
     * 类型判断对任意 server/tool 命名都无歧义。两端走同一实现,才不会对
     * "MCP 到底连了几个"给出两个答案——这正是 notes/380 的拉平纪律。
     */
    public static int connectedMcpServers(ToolRegistry tools) {
        java.util.Set<String> servers = new java.util.HashSet<>();
        for (dev.jclaudecode.tool.Tool tool : tools.all()) {
            String server = McpTool.serverNameOf(tool);
            if (server != null) {
                servers.add(server);
            }
        }
        return servers.size();
    }

    /** 当前 provider 的端点(notes/381 /doctor 连通性用;与 Provider 内部读法同源)。 */
    public static String baseUrlForProvider() {
        return Cli.isAnthropicProvider() ? System.getenv("ANTHROPIC_BASE_URL") : System.getenv("OPENAI_BASE_URL");
    }

    /** 当前 provider 的密钥。 */
    public static String apiKeyForProvider() {
        return Cli.isAnthropicProvider() ? System.getenv("ANTHROPIC_API_KEY") : System.getenv("OPENAI_API_KEY");
    }

    /** 把自检结果压成单行(TUI 的 notice 只容一行:计数 + 非正常项摘要)。 */
    public static String doctorNotice(java.util.List<Doctor.Item> items) {
        int bad = Doctor.count(items, Doctor.Status.FAIL);
        int warn = Doctor.count(items, Doctor.Status.WARN);
        StringBuilder sb = new StringBuilder("自检: ")
                .append(bad == 0 && warn == 0 ? "全部正常" : bad + " 异常 / " + warn + " 需注意");
        for (Doctor.Item item : items) {
            if (item.status() != Doctor.Status.OK) {
                sb.append(" · ").append(item.name()).append(' ')
                        .append(item.status().mark()).append(' ').append(clip(item.detail(), 40));
            }
        }
        if (bad == 0 && warn == 0) {
            sb.append(" — 详情: REPL /doctor");
        }
        return sb.toString();
    }

    /**
     * 双端命令面拉平(notes/380,阶段十一 G67):以下纯函数是 REPL 与 TUI 的<b>唯一</b>实现,
     * 两个前端各自只负责"把结果塞进多行输出 / 塞进单行 notice"——与 {@link #applyMode}
     * 同款"单一来源"纪律,避免同一命令在两个前端长出两套行为。
     */

    /**
     * R514:/mcp —— MCP 连接面板(server 状态/清单规模/最近调用延迟/最近错误),
     * 双端共用纯函数。REPL 传 {@code mcpClients}(有连接句柄,信息全);
     * TUI 不持有连接句柄,传 {@code null} —— 面板降级为"注册表归组 + 提示"
     * (命令面一致,详情见 REPL,与 /audit 的双端口径相同)。
     *
     * @param tools   当前注册表(按 server 归组工具)
     * @param clients 已连接的 MCP 客户端;null = 无句柄(降级展示)
     * @return 多行面板文本
     */
    public static String handleMcpPanel(dev.jclaudecode.tool.ToolRegistry tools,
            java.util.List<McpClient> clients) {
        // 按 server 归组注册表里的 MCP 工具(用适配器的归属字段,不做前缀字符串猜测)
        java.util.Map<String, List<String>> toolsByServer = new java.util.LinkedHashMap<>();
        for (dev.jclaudecode.tool.Tool tool : tools.all()) {
            String server = McpTool.serverNameOf(tool);
            if (server != null) {
                toolsByServer.computeIfAbsent(server, k -> new ArrayList<>())
                        .add(tool.spec().name());
            }
        }
        if (toolsByServer.isEmpty()) {
            return "[/mcp] 未连接任何 MCP server(全局层看 ~/.jcc/.mcp.json;"
                    + "项目层 .mcp.json 需 /trust-mcp 两步授权)。";
        }
        StringBuilder sb = new StringBuilder("[/mcp] 已连接 ").append(toolsByServer.size())
                .append(" 个 server:\n");
        java.util.Set<String> described = new java.util.HashSet<>();
        if (clients != null) {
            for (McpClient client : clients) {
                described.add(client.serverName());
                sb.append("  ").append(client.describe()).append('\n');
                List<String> names = toolsByServer.get(client.serverName());
                if (names != null) {
                    sb.append("    注册工具: ").append(String.join(", ", names)).append('\n');
                }
            }
        } else {
            sb.append("  (TUI 通道不持有连接句柄,连接状态/延迟/最近错误仅 REPL 的 /mcp 可见)\n");
        }
        for (var e : toolsByServer.entrySet()) {
            if (!described.contains(e.getKey())) {
                sb.append("  [").append(e.getKey()).append("] (连接句柄不在当前列表)注册工具: ")
                        .append(String.join(", ", e.getValue())).append('\n');
            }
        }
        return sb.toString().stripTrailing();
    }

    /**
     * R506:/audit —— 查看权限审计日志(R502 轮转后的 {@code audit.jsonl})最近条目,
     * 双端共用纯函数(REPL 直打;TUI 的 notice 单行通道只留首行)。
     *
     * <p>arg 形态:空 = 最近 20 条;纯数字 N = 最近 N 条(夹到 1~200);
     * {@code ALLOWED/ASK/DENIED}(大小写不敏感)= 按 verdict 过滤;可组合
     * (如 {@code /audit 50 DENIED})。读取走<b>尾部限量</b>(512KB)而非整文件加载 ——
     * 与 R500 对 BackgroundTasks 的口径一致,超大审计文件不会撑爆堆;
     * 尾部首行可能被截断,该行仅影响展示不影响判定。
     *
     * @param arg 命令参数(可空)
     * @return 多行结果文本
     */
    public static String handleAudit(String arg) {
        return handleAudit(arg, dev.jclaudecode.JccPaths.globalAssetDir().resolve("audit.jsonl"));
    }

    /** 测试接缝:显式指定审计文件。 */
    static String handleAudit(String arg, java.nio.file.Path auditFile) {
        if (!java.nio.file.Files.isRegularFile(auditFile)) {
            return "[/audit] 暂无审计日志(权限裁决未发生,或已用 JCC_AUDIT=0 关闭)。";
        }
        int limit = 20;
        String verdictFilter = null;
        if (arg != null && !arg.isBlank()) {
            for (String token : arg.strip().split("\\s+")) {
                if (token.matches("\\d+")) {
                    // R507(审查 §2.4):token 全是数字也可能超出 int(如 9999999999),
                    // 裸 Integer.parseInt 会抛 NumberFormatException 穿透 REPL/TUI 打死会话;
                    // parseIntOr 兜底(与 /rewind、/restore、/tasks kill 的既有口径一致)。
                    limit = Math.min(Math.max(parseIntOr(token, 20), 1), 200);
                } else {
                    String v = token.toUpperCase(java.util.Locale.ROOT);
                    if (v.equals("ALLOWED") || v.equals("ASK") || v.equals("DENIED")) {
                        verdictFilter = v;
                    } else {
                        return "[/audit] 无法识别的参数: " + token
                                + "(用法:/audit [条数] [ALLOWED|ASK|DENIED])";
                    }
                }
            }
        }
        List<String> lines;
        try {
            lines = tailLines(auditFile, 512 * 1024);
        } catch (IOException e) {
            return "[/audit] 读取审计日志失败: " + e.getMessage();
        }
        List<String> picked = new ArrayList<>();
        for (int i = lines.size() - 1; i >= 0 && picked.size() < limit; i--) {
            String line = lines.get(i);
            if (verdictFilter != null && !line.contains("\"verdict\":\"" + verdictFilter + "\"")) {
                continue;
            }
            picked.add(line);
        }
        if (picked.isEmpty()) {
            return "[/audit] " + auditFile.getFileName() + " 共约 " + lines.size()
                    + " 条(尾部 512KB),最近无匹配" + (verdictFilter == null ? "" : "(" + verdictFilter + ")")
                    + "条目。";
        }
        StringBuilder sb = new StringBuilder("[/audit] 最近 ").append(picked.size()).append(" 条");
        if (verdictFilter != null) {
            sb.append("(verdict=").append(verdictFilter).append(')');
        }
        sb.append("(新→旧):\n");
        for (String line : picked) {
            sb.append(line).append('\n');
        }
        return sb.toString().stripTrailing();
    }

    /**
     * R506:从文件尾部限量读取(最多 tailBytes 字节)。尾部首行若被截断则原样保留
     * (展示用,verdict 过滤对截断行可能失配 —— 可接受);按 UTF-8 解码。
     */
    private static List<String> tailLines(java.nio.file.Path file, int tailBytes) throws IOException {
        long size = java.nio.file.Files.size(file);
        long start = Math.max(0, size - tailBytes);
        byte[] data = new byte[(int) (size - start)];
        try (var raf = new java.io.RandomAccessFile(file.toFile(), "r")) {
            raf.seek(start);
            raf.readFully(data);
        }
        List<String> lines = new ArrayList<>();
        for (String line : new String(data, StandardCharsets.UTF_8).split("\n", -1)) {
            if (!line.isBlank()) {
                lines.add(line.strip());
            }
        }
        return lines;
    }

    /** /usage 的单行摘要(TUI 的 notice 是单行通道;多行全文仍走 {@code UsageTracker#summary})。 */
    public static String usageNotice(dev.jclaudecode.llm.UsageTracker tracker) {
        StringBuilder sb = new StringBuilder()
                .append("用量: 输入 ").append(tracker.totalInput())
                .append(" / 输出 ").append(tracker.totalOutput())
                .append(" token(共 ").append(tracker.turns()).append(" 轮)");
        if (tracker.cacheRead() > 0 || tracker.cacheCreation() > 0) {
            sb.append(" · 缓存命中 ").append(tracker.cacheRead())
                    .append(" / 写入 ").append(tracker.cacheCreation());
        }
        double cost = tracker.costUsd();
        sb.append(cost >= 0
                ? String.format(java.util.Locale.ROOT, " · 约 $%.4f", cost)
                : " · 未配单价(JCC_PRICE_*_PER_MTOK)");
        return sb.toString();
    }

    /**
     * 解析整数环境变量,非法/缺失时用默认值(审查 §2.23,round 490)。
     *
     * <p>为什么不直接 {@code Long.parseLong}:它抛 {@code NumberFormatException}
     * (未检查),会一路穿透 REPL/TUI 主循环把进程打挂 —— 一个拼错的环境变量
     * 就让整个工具起不来,而报错信息还跟"环境变量"毫无关系,极难定位。
     * 与 {@code Hooks.readTimeout}、{@code Checkpoints.effectiveKeep} 的既有口径一致:
     * 配置非法就回落默认,不阻塞启动。
     *
     * @param raw      原始取值;null/空白均视为"未设置"
     * @param fallback 缺失或非法时的默认值
     * @return 解析结果或 {@code fallback}
     */
    public static long parseLongOr(String raw, long fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Long.parseLong(raw.strip());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /**
     * 同 {@link #parseLongOr},整数版。
     *
     * @param raw      原始取值
     * @param fallback 缺失或非法时的默认值
     * @return 解析结果或 {@code fallback}
     */
    public static int parseIntOr(String raw, int fallback) {
        return (int) Math.max(Integer.MIN_VALUE,
                Math.min(Integer.MAX_VALUE, parseLongOr(raw, fallback)));
    }
    /** 单行化并截断(notice/单行通道用)。 */
    static String clip(String text, int max) {
        String one = text.replace('\n', ' ').replace('\r', ' ').strip();
        return one.length() <= max ? one : dev.jclaudecode.tool.TruncateService.safeCut(one, max) + "…";
    }

    /**
     * R488:/trust-hooks;R489:/trust-mcp —— 查看并信任项目层 hooks / MCP(两步制,审查 P1 修复)。
     *
     * <p><b>为什么需要它</b>:项目层 {@code .jclaudecode/settings.json} 的 hooks 与
     * {@code .mcp.json} 的 mcpServers 都随仓库分发,且都是"启动即执行的本机代码"
     * (shell 命令 / stdio 子进程)。默认拒绝执行未信任的项目层配置,本命令负责
     * "让用户看清楚要授权什么,再授权"。
     *
     * <p><b>两步制(informed consent 的真正落地)</b>:此前实现是"先写台账、原文拼在返回
     * 文案里事后展示"——展示时授权已经完成,一次误触/被注入的 /trust-hooks 即完成授权。
     * 现在 {@code /trust-hooks} 只预览(打印配置段原文与指纹,<b>不写台账</b>),
     * {@code /trust-hooks confirm} 才真正落账。两类共用 {@link #handleTrust} 是因为
     * 授权流程的每一步(定位文件、算指纹、查台账、展示原文、写台账)完全相同。
     *
     * @param cwd 工作目录
     * @return 多行结果文本
     */
    public static String handleTrustHooks(Path cwd) {
        return handleTrustHooks(cwd, dev.jclaudecode.tool.ProjectTrust.trustFile(), false);
    }

    /** /trust-hooks confirm:预览确认后的真正落账入口。 */
    public static String handleTrustHooksConfirm(Path cwd) {
        return handleTrustHooks(cwd, dev.jclaudecode.tool.ProjectTrust.trustFile(), true);
    }

    /** 测试接缝:显式指定信任台账(一步直接授权,不碰真实 ~/.jclaudecode)。 */
    static String handleTrustHooks(Path cwd, Path trustFile) {
        return handleTrustHooks(cwd, trustFile, true);
    }

    static String handleTrustHooks(Path cwd, Path trustFile, boolean confirmed) {
        return handleTrust(dev.jclaudecode.tool.ProjectTrust.Kind.HOOKS, cwd, trustFile, confirmed);
    }

    /** R489:/trust-mcp —— 查看并信任项目层 MCP 服务器(两步制,语义同 {@link #handleTrustHooks})。 */
    public static String handleTrustMcp(Path cwd) {
        return handleTrustMcp(cwd, dev.jclaudecode.tool.ProjectTrust.trustFile(), false);
    }

    /** /trust-mcp confirm:预览确认后的真正落账入口。 */
    public static String handleTrustMcpConfirm(Path cwd) {
        return handleTrustMcp(cwd, dev.jclaudecode.tool.ProjectTrust.trustFile(), true);
    }

    /** 测试接缝:显式指定信任台账(一步直接授权,不碰真实 ~/.jclaudecode)。 */
    static String handleTrustMcp(Path cwd, Path trustFile) {
        return handleTrustMcp(cwd, trustFile, true);
    }

    static String handleTrustMcp(Path cwd, Path trustFile, boolean confirmed) {
        return handleTrust(dev.jclaudecode.tool.ProjectTrust.Kind.MCP, cwd, trustFile, confirmed);
    }

    /** 第 67 批 /trust-prompts：预览项目提示词注入面（JCC.md/skills/commands/agents/systemAppend）。 */
    public static String handleTrustPrompts(Path cwd) {
        return handleTrustPrompts(cwd, dev.jclaudecode.tool.ProjectTrust.trustFile(), false);
    }

    /** /trust-prompts confirm：逐文件指纹落账。 */
    public static String handleTrustPromptsConfirm(Path cwd) {
        return handleTrustPrompts(cwd, dev.jclaudecode.tool.ProjectTrust.trustFile(), true);
    }

    /** 测试接缝：显式台账 + 一步授权。 */
    static String handleTrustPrompts(Path cwd, Path trustFile) {
        return handleTrustPrompts(cwd, trustFile, true);
    }

    static String handleTrustPrompts(Path cwd, Path trustFile, boolean confirmed) {
        List<Path> files = dev.jclaudecode.tool.ProjectTrust.projectPromptFiles(cwd);
        String append = dev.jclaudecode.tool.SettingsManager.projectSystemAppendRaw(cwd);
        Path settingsFile = dev.jclaudecode.JccPaths.projectSettingsForRead(cwd);
        boolean hasAppend = append != null && !append.isBlank();
        if (files.isEmpty() && !hasAppend) {
            return "[/trust-prompts] 项目层没有提示词内容,无需授权";
        }
        Path root = cwd.toAbsolutePath().normalize();
        List<String> lines = new ArrayList<>();
        int pending = 0;
        int trusted = 0;
        for (Path file : files) {
            boolean ok = dev.jclaudecode.tool.ProjectTrust.isPromptFileTrusted(trustFile, file);
            if (ok) {
                trusted++;
            } else {
                pending++;
            }
            String hash = dev.jclaudecode.tool.ProjectTrust.promptFileHash(file);
            String fp8 = hash == null ? "读取失败" : hash.substring(0, Math.min(8, hash.length()));
            String rel;
            try {
                rel = root.relativize(file.toAbsolutePath().normalize()).toString();
            } catch (RuntimeException e) {
                rel = file.toString();
            }
            lines.add((ok ? "  [已信任] " : "  [未授权] ") + rel + " (指纹 " + fp8 + ")");
        }
        if (hasAppend) {
            boolean ok = dev.jclaudecode.tool.ProjectTrust.isPromptTextTrusted(trustFile, settingsFile, append);
            if (ok) {
                trusted++;
            } else {
                pending++;
            }
            String rel;
            try {
                rel = root.relativize(settingsFile.toAbsolutePath().normalize()).toString();
            } catch (RuntimeException e) {
                rel = settingsFile.toString();
            }
            lines.add((ok ? "  [已信任] " : "  [未授权] ") + rel + "#systemAppend");
        }
        String listing = String.join("\n", lines);
        if (pending == 0) {
            return "[/trust-prompts] 项目层提示词已信任(共 " + trusted + " 项),无需重复授权。";
        }
        if (!confirmed) {
            return "[/trust-prompts] 该项目层提示词尚未授权(" + pending + " 项未授权)。以下内容会进入模型上下文"
                    + "(JCC.md / skills / commands / agents / settings.systemAppend):\n" + listing
                    + "\n确认可信后执行 /trust-prompts confirm 完成授权(逐文件指纹);"
                    + "改动任一提示词文件后指纹变化,需重新执行 /trust-prompts confirm。";
        }
        try {
            int count = dev.jclaudecode.tool.ProjectTrust.trustProjectPrompts(trustFile, cwd);
            return "[/trust-prompts] 已信任该项目层提示词(" + count + " 项,逐文件指纹),**下次启动生效**。\n"
                    + listing + "\n注意:任一提示词文件改动后指纹变化,需重新执行 /trust-prompts confirm。";
        } catch (IOException e) {
            return "[/trust-prompts] 写入信任台账失败: " + e.getMessage()
                    + "(可改用环境变量 JCC_TRUST_PROJECT_PROMPTS=1 临时信任)";
        }
    }

    /**
     * 授权流程的共用实现。
     *
     * @param confirmed false = 只预览(展示配置段原文与指纹,<b>不写台账</b>,
     *                  指路 {@code <cmd> confirm});true = 展示原文并写台账
     */
    private static String handleTrust(dev.jclaudecode.tool.ProjectTrust.Kind kind, Path cwd,
            Path trustFile, boolean confirmed) {
        String cmd = kind == dev.jclaudecode.tool.ProjectTrust.Kind.MCP ? "/trust-mcp" : "/trust-hooks";
        String envVar = kind == dev.jclaudecode.tool.ProjectTrust.Kind.MCP
                ? "JCC_TRUST_PROJECT_MCP" : "JCC_TRUST_PROJECT_HOOKS";
        String subtree = kind.subtreeKey();
        Path projectFile = dev.jclaudecode.tool.ProjectTrust.configFileOf(kind, cwd);
        String fingerprint = dev.jclaudecode.tool.ProjectTrust.fingerprintOf(kind, projectFile);
        if (fingerprint.isBlank()) {
            return "[" + cmd + "] 项目层没有 " + kind.label() + " 配置,无需授权(检查过的文件: "
                    + projectFile + ")";
        }
        String fp8 = fingerprint.substring(0, Math.min(8, fingerprint.length()));
        if (dev.jclaudecode.tool.ProjectTrust.isTrusted(kind, trustFile, projectFile, fingerprint)) {
            return "[" + cmd + "] 项目层 " + kind.label() + " 已信任(指纹 " + fp8 + "),无需重复授权。";
        }
        String content;
        try {
            com.fasterxml.jackson.databind.JsonNode root = new com.fasterxml.jackson.databind.ObjectMapper()
                    .readTree(Files.readString(projectFile, StandardCharsets.UTF_8));
            com.fasterxml.jackson.databind.JsonNode section = root == null ? null : root.path(subtree);
            content = section == null || !section.isObject()
                    ? "(无法解析 " + subtree + " 段)" : section.toPrettyString();
        } catch (Exception e) {
            return "[" + cmd + "] 读取 " + projectFile + " 失败: " + e.getMessage();
        }
        if (!confirmed) {
            // 预览:只展示,绝不写台账。授权必须发生在"用户看清楚内容之后"的显式 confirm
            return "[" + cmd + "] 该项目层 " + kind.label() + " 尚未授权。以下是将要授权的 "
                    + projectFile + " 的 " + subtree + " 段原文(指纹 " + fp8 + "),"
                    + "确认可信后执行 " + cmd + " confirm 完成授权:\n" + content
                    + "\n注意:该文件的 " + subtree + " 段一旦改动,指纹变化,"
                    + "需重新执行 " + cmd + " confirm。";
        }
        try {
            dev.jclaudecode.tool.ProjectTrust.trust(kind, trustFile, projectFile, fingerprint);
        } catch (IOException e) {
            return "[" + cmd + "] 写入信任台账失败: " + e.getMessage()
                    + "(可改用环境变量 " + envVar + "=1 临时信任)";
        }
        return "[" + cmd + "] 已信任该项目层 " + kind.label() + "(指纹 " + fp8 + "),**下次启动生效**。\n"
                + "授权内容(" + projectFile + " 的 " + subtree + " 段):\n" + content + "\n"
                + "注意:该文件的 " + subtree + " 段一旦改动,指纹变化,需重新授权。";
    }

    /**
     * R460/461:/sessions 会话管理(双端共用纯函数)。arg 形态:
     * 无参=列表(最多 10);{@code rename <id前缀> <名称>};{@code rm <id前缀>}(软删);
     * {@code find <关键词>}。返回多行文本(REPL 直印;TUI 压缩为单行 notice)。
     */
    public static String handleSessions(Path cwd, String arg) {
        List<Path> sessions;
        try {
            sessions = dev.jclaudecode.session.Session.listSessions(cwd);
        } catch (IOException e) {
            return "[/sessions] 列表失败: " + e.getMessage();
        }
        return handleSessionsFrom(sessions, arg);
    }

    /** 测试接缝:注入会话文件列表(handleSessions 读取真实根;测试注入 @TempDir 文件)。 */
    /**
     * R493:/cleanup —— 会话目录垃圾清理(机制学自 soloncode-ref 的 SessionJanitor)。
     *
     * <p>默认<b>只读</b>:报告"扫了多少、保留多少、新鲜度保护跳过多少、可清理多少",
     * 不碰任何文件;确认后才用 {@code /cleanup apply} 真删。
     * 清理判据与安全边界见 {@link dev.jclaudecode.session.SessionJanitor}。
     *
     * @param arg 空 = 只读报告;{@code apply} = 执行清理
     * @return 一行/多行报告
     */
    public static String handleCleanup(String arg) {
        boolean apply = arg != null && arg.strip().equals("apply");
        var scan = dev.jclaudecode.session.SessionJanitor.scan();
        StringBuilder sb = new StringBuilder();
        sb.append("[/cleanup] 扫描 ").append(scan.scanned()).append(" 个项目目录:保留 ")
                .append(scan.kept()).append("、新鲜度保护 ").append(scan.tooFresh())
                .append("、可清理 ").append(scan.zombieCount());
        if (scan.zombieCount() == 0) {
            sb.append("\n无需清理。");
            return sb.toString();
        }
        if (!apply) {
            sb.append("\n(只读报告,未删任何东西。判据:目录内除 *.tmp 崩溃残留外没有任何条目,")
                    .append("且近 ").append(dev.jclaudecode.session.SessionJanitor.DEFAULT_FRESHNESS.toMinutes())
                    .append(" 分钟未改动;软删会话与会话文件一律保留)")
                    .append("\n确认后执行:/cleanup apply");
            return sb.toString();
        }
        var purge = dev.jclaudecode.session.SessionJanitor.purge(scan.zombies());
        sb.append("\n已删除 ").append(purge.deleted()).append(" 个目录");
        if (!purge.failures().isEmpty()) {
            sb.append(";").append(purge.failures().size()).append(" 个失败(下次再试,余者已跳过)");
            purge.failures().stream().limit(3).forEach(f -> sb.append("\n  ").append(f));
        }
        return sb.toString();
    }

    static String handleSessionsFrom(List<Path> sessions, String arg) {
        String[] parts = arg == null ? new String[0] : arg.strip().split("\\s+", 2);
        StringBuilder sb = new StringBuilder();
        if (parts.length == 0 || parts[0].isEmpty()) {
            if (sessions.isEmpty()) {
                return "[/sessions] 本项目暂无会话";
            }
            sb.append("最近会话(本项目,最多 10,共 ").append(sessions.size()).append("):");
            sessions.stream().limit(10).forEach(p ->
                    sb.append("\n  ").append(dev.jclaudecode.session.Session.summaryLine(p)));
            sb.append("\n子命令: /sessions rename <id前缀> <名称> | /sessions rm <id前缀>(软删) | /sessions find <关键词>");
            return sb.toString();
        }
        switch (parts[0]) {
            case "rename" -> {
                String[] rest = parts.length > 1 ? parts[1].split("\\s+", 2) : new String[0];
                if (rest.length < 2 || rest[0].isBlank() || rest[1].isBlank()) {
                    return "[/sessions] 用法: /sessions rename <id前缀> <名称>";
                }
                try {
                    dev.jclaudecode.session.Session s =
                            dev.jclaudecode.session.Session.findByPrefix(sessions, rest[0]);
                    if (s == null) {
                        return "[/sessions] id 前缀 \"" + rest[0] + "\" 未唯一命中(先 /sessions 看列表)";
                    }
                    s.rename(rest[1].strip());
                    return "[/sessions] 已重命名为 \"" + rest[1].strip() + "\"";
                } catch (IOException e) {
                    return "[/sessions] 重命名失败: " + e.getMessage();
                }
            }
            case "rm" -> {
                if (parts.length < 2 || parts[1].isBlank()) {
                    return "[/sessions] 用法: /sessions rm <id前缀>(软删,可用手工去后缀恢复)";
                }
                try {
                    dev.jclaudecode.session.Session s =
                            dev.jclaudecode.session.Session.findByPrefix(sessions, parts[1]);
                    if (s == null) {
                        return "[/sessions] id 前缀 \"" + parts[1] + "\" 未唯一命中";
                    }
                    Path moved = s.softDelete();
                    return "[/sessions] 已软删(恢复=去 .deleted 后缀): " + moved.getFileName();
                } catch (IOException e) {
                    return "[/sessions] 删除失败: " + e.getMessage();
                }
            }
            case "find" -> {
                if (parts.length < 2 || parts[1].isBlank()) {
                    return "[/sessions] 用法: /sessions find <关键词>";
                }
                String needle = parts[1];
                sb.append("包含 \"").append(needle).append("\" 的会话:");
                int found = 0;
                for (Path p : sessions) {
                    if (found >= 10) {
                        sb.append("\n  …(仅显示前 10)");
                        break;
                    }
                    try {
                        // R544(P2-9)：不再整读 —— 一个长会话的 transcript 可到几十~几百 MB
                        // （工具输出全量落盘），而这里是“对每个会话逐个 readString 再 contains”，
                        // 循环里 OOM 会直接打死 REPL。改流式逐行 + 单文件行数上限
                        // （跟 Session.firstUserSnippet 的“最多读前 60 行”同一范式）。
                        if (transcriptContains(p, needle)) {
                            sb.append("\n  ").append(
                                    dev.jclaudecode.session.Session.summaryLine(p));
                            found++;
                        }
                    } catch (IOException ignored) {
                        // 单文件读失败跳过
                    }
                }
                if (found == 0 && sb.indexOf("\n  ") < 0) {
                    return "[/sessions] 未找到包含 \"" + needle + "\" 的会话";
                }
                return sb.toString();
            }
            default -> {
                return "[/sessions] 未知子命令 \"" + parts[0] + "\"(可用: rename / rm / find,或无参列表)";
            }
        }
    }

    /** {@link #transcriptContains} 的单文件扫描上限（行）。 */
    static final int SESSION_FIND_MAX_LINES = 20_000;

    /**
     * /sessions find 专用：流式扫转写文件找关键词，单文件最多扫 {@code SESSION_FIND_MAX_LINES} 行。
     *
     * <p>超限就停（当“未命中”）：漏一个超长会话的代价远小于把整个项目目录读进堆。
     */
    static boolean transcriptContains(Path transcript, String needle) throws java.io.IOException {
        try (var reader = java.nio.file.Files.newBufferedReader(transcript, StandardCharsets.UTF_8)) {
            String line;
            int scanned = 0;
            while ((line = reader.readLine()) != null) {
                if (++scanned > SESSION_FIND_MAX_LINES) {
                    return false;
                }
                if (line.contains(needle)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** /init 初始化脚手架(FR-09 / round 35 / notes/36): */
    public static String historyNotice(dev.jclaudecode.cli.InputHistory history) {
        return historyNotice(history.recent(dev.jclaudecode.cli.InputHistory.DEFAULT_RECENT));
    }

    /** 测试接缝：直接给最近输入列表（SlashHandlers.history 只读一次文件）。 */
    static String historyNotice(List<String> recent) {
        if (recent.isEmpty()) {
            return "(暂无历史记录)";
        }
        int from = Math.max(0, recent.size() - 5);
        StringBuilder sb = new StringBuilder("最近 " + recent.size() + " 条(末 5):");
        for (int i = from; i < recent.size(); i++) {
            sb.append(" [").append(i + 1).append("] ").append(clip(recent.get(i), 24));
        }
        return sb.toString();
    }

    /** /theme 参数校验:合法返回小写主题名,非法/空返回 null。 */
    static String normalizeTheme(String arg) {
        if (arg == null || arg.isBlank()) {
            return null;
        }
        String name = arg.strip().toLowerCase(java.util.Locale.ROOT);
        return name.equals("plain") || name.equals("default") ? name : null;
    }

    /**
     * 把主题写进项目 settings.json(notes/380:从 {@code Fullscreen} 迁出,REPL/TUI 同一实现)。
     * read-modify-write 保留既有字段;fail-soft:任何 IO/JSON 失败返回 false
     * (主题切换本身仍在本进程生效,只是没落盘)。
     */
    public static boolean persistTheme(Path cwd, String name) {
        // 审查批次 1 严重 1:写永远落新位置(notes/379 "双读单写"),但基线取
        // SettingsManager.projectSettingsForWrite —— 新位置不存在时以旧 .jcc/settings.json
        // 内容为基线。否则旧布局项目切一次配色就会建出空壳新文件,遮蔽旧文件,
        // 把用户的 deny/hooks/systemAppend 一起废掉(改配色不该动安全规则)。
        Path settingsFile = dev.jclaudecode.JccPaths.projectSettingsFile(cwd);
        try {
            com.fasterxml.jackson.databind.ObjectMapper mapper =
                    new com.fasterxml.jackson.databind.ObjectMapper();
            com.fasterxml.jackson.databind.node.ObjectNode root =
                    dev.jclaudecode.tool.SettingsManager.projectSettingsForWrite(cwd);
            if (!Files.isRegularFile(settingsFile)) {
                Files.createDirectories(settingsFile.getParent());
            }
            root.put("theme", name);
            // R541(P1-4)：这里写的正是安全设置文件（permissions/hooks 同一份）—— 必须走原子写。
            // 旧的 writeValue(toFile) 直接截断，ENOSPC/断电/进程被杀会留下半截 JSON，
            // 而那层的解析失败降级为"空层"（deny 一起消失，fail-open）。
            dev.jclaudecode.tool.SettingsManager.writeAtomically(settingsFile,
                    mapper.writerWithDefaultPrettyPrinter().writeValueAsString(root) + System.lineSeparator());
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 切换权限模式(notes/338,学自 soloncode-ref 的 plan/acceptEdits/sandbox 档位)。
     *
     * <p><b>为什么模式与 plan 互斥</b>:两者都能表达"更严/更松",同时打开会出现
     * "sandbox 里套着 plan"这类无法解释的状态。故切模式即清 plan,{@code /plan} 切回 default。</p>
     *
     * @param gate 权限网关(就地修改)
     * @param arg  模式名;null/空表示只查询当前模式
     * @return 给用户看的提示文案
     */
    public static String applyMode(PermissionGate gate, String arg) {
        String usage = "可用: default(默认) / acceptEdits(编辑免确认,Bash 仍问) / sandbox(只读+工作区内写)";
        if (arg == null || arg.isBlank()) {
            return "当前权限模式: " + gate.modeName() + "。" + usage;
        }
        switch (arg) {
            case "default" -> {
                gate.setMode(PermissionGate.Mode.DEFAULT);
                gate.setPlanMode(false);
                return "已切到 default 模式:只读自动放行,写/执行按规则或询问。";
            }
            case "acceptEdits" -> {
                gate.setMode(PermissionGate.Mode.ACCEPT_EDITS);
                gate.setPlanMode(false);
                return "已切到 acceptEdits 模式:Edit/Write 不再逐个确认;Bash 仍需确认。";
            }
            case "sandbox" -> {
                gate.setMode(PermissionGate.Mode.SANDBOX);
                gate.setPlanMode(false);
                return "已切到 sandbox 模式:只读工具 + 工作区内写 + Bash 只读命令,其余一律拒绝"
                        + "(该档优先于 --dangerously-skip-permissions)。";
            }
            default -> {
                return "未知模式: " + arg + "。" + usage;
            }
        }
    }

    static void printStatus(ChatProvider provider, Session session,
                            PermissionGate gate, boolean planFeatures, java.io.PrintStream out) {
        SlashHandlers.status(provider, session, gate, planFeatures,
                System.getenv().getOrDefault("JCC_THEME", "default"), null).printFull(out);
    }

    /**
     * 状态行组装(notes/200 D3,round 263):单一口径,输出 5 行(provider/model、权限模式、
     * 会话、上下文占用、主题),不含 [status] 头。
     * <p><b>共同消费方(改签名须同步)</b>:CLI {@link #printStatus} 与 TUI
     * {@code Fullscreen.statusNotice}(notes/228 G42,round 292 补注)。
     * theme 由调用方传入:CLI 取 env,TUI 取运行期 palette(运行期可切,比 env 准)。
     *
     * @return 不可变状态行列表
     */
    public static java.util.List<String> statusLines(ChatProvider provider, Session session,
                                                     PermissionGate gate, boolean planFeatures, String theme) {
        String mode = gate.isBypassAll() ? "bypass(--dangerously-skip-permissions)"
                : gate.isPlanMode() ? "plan(只读探索)"
                : gate.mode() == dev.jclaudecode.tool.PermissionGate.Mode.SANDBOX ? "sandbox(只读+区内写)"
                : gate.mode() == dev.jclaudecode.tool.PermissionGate.Mode.ACCEPT_EDITS ? "acceptEdits(编辑免确认)"
                : "normal";
        // 上下文占用:复用 TokenEstimator(与 footer、/model 分支一致口径,200k 为 JCC_CONTEXT_LIMIT 默认)
        String context = dev.jclaudecode.loop.TokenEstimator.statusText(session.messages(), 200_000);
        return List.of(
                "provider/model: " + provider.info().displayName() + " / " + provider.info().model(),
                "permission mode: " + mode + (planFeatures ? "" : "  (plan 特性未启用)"),
                "session: " + session.sessionId() + " (" + session.messages().size() + " 条消息)",
                "context: " + context,
                "theme: " + theme);
    }

    /** {@code --detail} 默认展示的最近条数（完整列表用 {@code --detail all}）。 */
    static final int USAGE_DETAIL_LIMIT = 20;

    /**
     * {@code /usage [--detail [all] | --rebuild]} 的统一输出体（逐调用用量账本）。
     *
     * <p>默认档读内存累计器 + 原始记录条数/派生视图状态；{@code --detail} 读转写里的逐调用
     * 原始记录；{@code --rebuild} 从原始记录重建派生聚合视图。无 tracker 且无参数时保持既有降级文案。
     */
    public static String usageCommand(String arg, Session session, UsageTracker tracker, Path cwd) {
        String mode = arg == null ? "" : arg.strip();
        if (mode.isEmpty()) {
            if (tracker == null && session == null) {
                return "(尚无用量 —— 先运行一个任务)";
            }
            return usageSummary(tracker, session, cwd);
        }
        if ("--detail".equals(mode) || "--detail all".equals(mode)) {
            return usageDetail(session, "--detail all".equals(mode));
        }
        if ("--rebuild".equals(mode)) {
            return usageRebuild(session, cwd);
        }
        return "用法: /usage [--detail [all] | --rebuild]\n"
                + "  /usage                本会话用量摘要 + 派生视图状态\n"
                + "  /usage --detail       逐调用原始记录(最近 " + USAGE_DETAIL_LIMIT + " 条)\n"
                + "  /usage --detail all   逐调用原始记录(全部)\n"
                + "  /usage --rebuild      由原始记录重建派生聚合视图(删除后可用)";
    }

    /** 摘要：内存累计器 + 原始记录条数 + 派生视图新鲜度。 */
    private static String usageSummary(UsageTracker tracker, Session session, Path cwd) {
        int records = session == null ? 0 : session.usages().size();
        StringBuilder sb = new StringBuilder();
        if (tracker != null) {
            sb.append(tracker.summary());
        } else if (records > 0) {
            // 有持久化记录时不能再说"尚无用量"：那是自相矛盾的降级文案。
            sb.append("本会话已持久化 ").append(records)
                    .append(" 条逐调用用量记录(内存累计器暂无数据;可用 /usage --detail 查看)");
        } else {
            sb.append("(尚无用量 —— 先运行一个任务)");
        }
        sb.append('\n').append("明细: 转写内 ").append(records).append(" 条逐调用原始记录");
        if (cwd != null && session != null) {
            Path file = UsageLedger.fileFor(cwd, session.sessionId());
            com.fasterxml.jackson.databind.JsonNode view = UsageLedger.loadFile(file);
            if (view == null) {
                sb.append(" · 派生视图未生成(/usage --rebuild)");
            } else if (UsageLedger.stale(view, cwd, session.transcriptFile())) {
                sb.append(" · 派生视图已过期(/usage --rebuild)");
            } else {
                sb.append(" · 派生视图 ").append(file.getFileName())
                        .append("(源 ").append(view.path("sourceRecords").asInt()).append(" 条)");
            }
        }
        return sb.toString();
    }

    /** 逐调用原始记录（这是"可回溯到某一轮"的落点）。 */
    private static String usageDetail(Session session, boolean all) {
        java.util.List<UsageRecord> records = session == null
                ? java.util.List.of() : session.usages();
        if (records.isEmpty()) {
            return "本会话暂无逐调用用量记录(供应商未回 usage 的轮次会记为估算)";
        }
        int from = all ? 0 : Math.max(0, records.size() - USAGE_DETAIL_LIMIT);
        StringBuilder sb = new StringBuilder("逐调用用量(").append(records.size())
                .append(" 轮;m=实测 / e=估算)");
        for (int i = from; i < records.size(); i++) {
            UsageRecord r = records.get(i);
            sb.append('\n').append(String.format(java.util.Locale.ROOT, "  #%d %s in=%s out=%s",
                    i + 1, r.measured() ? "m" : "e", tokenText(r.inputTokens()),
                    tokenText(r.outputTokens())));
            if (r.cacheReadTokens() >= 0 || r.cacheCreationTokens() >= 0) {
                sb.append(" cache=").append(tokenText(r.cacheReadTokens()))
                        .append('/').append(tokenText(r.cacheCreationTokens()));
            }
            if (r.providerId() != null && !r.providerId().isBlank()) {
                sb.append(" @").append(r.providerId());
            }
            if (r.modelId() != null && !r.modelId().isBlank()) {
                sb.append('/').append(r.modelId());
            }
        }
        if (!all && from > 0) {
            sb.append('\n').append("(仅显示最近 ").append(USAGE_DETAIL_LIMIT)
                    .append(" 条;更早的用 /usage --detail all,完整原文见 ")
                    .append(session.transcriptFile().getFileName()).append(')');
        }
        return sb.toString();
    }

    /** 未知 token（-1）显示为 ?，不冒充 0。 */
    private static String tokenText(long value) {
        return value < 0 ? "?" : Long.toString(value);
    }

    /** 由原始记录重建派生聚合视图。 */
    private static String usageRebuild(Session session, Path cwd) {
        if (cwd == null) {
            return "重建失败: 缺少项目目录";
        }
        if (session == null) {
            return "重建失败: 缺少会话";
        }
        try {
            Path file = UsageLedger.rebuild(session, cwd);
            com.fasterxml.jackson.databind.JsonNode view = UsageLedger.loadFile(file);
            com.fasterxml.jackson.databind.JsonNode totals = view == null ? null : view.path("totals");
            long measured = totals == null ? 0 : totals.path("measured").path("turns").asLong();
            long estimated = totals == null ? 0 : totals.path("estimated").path("turns").asLong();
            return "已重建派生视图: " + file
                    + "\n  源记录 " + (view == null ? 0 : view.path("sourceRecords").asInt())
                    + " 条 · 实测 " + measured + " 轮 / 估算 " + estimated + " 轮";
        } catch (IOException e) {
            return "重建失败: " + e.getMessage();
        }
    }
}
