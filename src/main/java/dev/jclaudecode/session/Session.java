package dev.jclaudecode.session;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import dev.jclaudecode.model.Role;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * 会话:持有内存消息列表,并把每条消息以 API 形态逐行写入 JSONL 转写文件。
 *
 * <p><b>转写格式(JSONL,每行一个 JSON 对象,UTF-8)</b>:
 * <ul>
 *   <li>{@code {"type":"session_meta", "sessionId":..., "provider":..., "model":..., "createdAt":...}}
 *       —— 可选首行,记录会话创建时的 provider/model,{@code resume} 时用它恢复默认模型;</li>
 *   <li>{@code {"type":"compaction", "summary":..., "preservedMessages":N}}
 *       —— 压缩点行。每次压缩追加一行,压缩时的历史消息行会被丢弃,只保留压缩点;</li>
 *   <li>{@code {"role":"user"|"assistant", "content":[ ...块... ]}}
 *       —— 消息行,即 {@link Message#toJsonNode()} 的原样输出。</li>
 * </ul>
 * 三类行都<u>按产生顺序</u>追加在 {@code transcript} 列表里;落盘时若 {@code meta != null} 会先写 meta 行。
 *
 * <p><b>落盘策略(R515):增量追加为主,全量重写兜底</b>。磁盘状态与内存"只差最后一条
 * 消息行"且 meta 未变时,{@link #add(Message)} 走 <b>O(1) 单行追加</b>;任何结构性变更
 * ({@link #compact(List, String)} / 回退 / reset / meta 变更)或账本失配,则整体重写:
 * 整个 {@code transcript} 写到 {@code <file>.tmp} 临时文件,再用 {@code ATOMIC_MOVE}
 * rename 覆盖目标文件 —— rename 在多数文件系统上是原子的,读到的要么是全旧要么是全新。
 * 增量追加不做 rename,进程恰好死在单行 write 中间会留下<b>半行损坏</b>:resume 对坏行
 * 按"跳过+警告"容错,且任何一次全量重写都会清掉 —— 这是 O(1) 追加换来的已知取舍
 * (此前每条消息全量重写是 O(n²) 写放大,长会话不可持续)。
 *
 * <p><b>会话目录命名规则</b>:{@code ~/.jcc/projects/<cwd-key>/<sessionId>.jsonl},
 * 其中 {@code cwd-key} 由 {@link #projectKey(Path)} 生成:可读 ASCII 前缀(绝对路径逐字符净化后
 * 取末尾 40 字符)+ {@code -} + 绝对路径 SHA-256 前 16 位(notes/380 G66)。
 * 哈希尾缀保证「仅非 ASCII 部分不同」的目录不再碰撞(旧实现逐字符替换会碰撞 —— 那是
 * {@link #legacyProjectKey(Path)} 的历史键;旧键目录只做兼容读,{@link #listSessions(Path)}
 * 与 {@code resume} 查找时新键目录在前、旧键目录在后)。{@code sessionId} 是随机 UUID。
 * (第 17 批 §2.26:删除此前遗留的「已知缺陷(未修):非 ASCII 目录名碰撞」段 —— 该缺陷
 * 已由 G66 修复,旧注释与实现不符。)
 *
 * <p><b>并发契约</b>:所有会改动 {@code messages} / {@code transcript} / {@code meta} 的
 * 公开方法都加了 {@code synchronized}(锁 {@code this}),因此单次调用是原子的;
 * 但"读-改-写"的复合操作(例如先 {@link #messages()} 再 {@link #add(Message)})
 * 不是原子的,调用方需要时须自行在外层加同步。
 * {@link #messages()} 与 {@link #compactions()} 返回的是不可修改视图,
 * 遍历时若另一线程正在写入会抛 {@link java.util.ConcurrentModificationException}。
 *
 * 学习依据:
 * - docs/notes/01:官方会话以 JSONL 存于 ~/.claude/projects/,支持 resume/fork;
 *   "先落盘再进 API 循环"保证中途被杀也能恢复。
 * - 存的是"发给模型时的形态"(role + content[]),回放时不需要二次翻译。
 * - docs/notes/12(v0.2):压缩点是会话结构的一部分 —— JSONL 落
 *   {"type":"compaction","summary":...,"preservedMessages":N} 行,resume 可恢复,
 *   请求时摘要前置 system prompt。
 * - 落盘:内存维护完整转写行列表,每次追加后整体原子重写(tmp + ATOMIC_MOVE,
 *   防半写,notes/09);保证多条消息在文件中持续累积,resume 可恢复全部历史。
 */
public final class Session {

    /** 数据根目录 {@code ~/.jcc}(其下 {@code projects/<项目>/<sessionId>.jsonl} 存放转写)。 */
    public static final Path ROOT = dev.jclaudecode.JccPaths.globalDataDir();

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final String sessionId;
    private final Path transcriptFile;
    private final List<Message> messages = new ArrayList<>();
    private final List<CompactionRecord> compactions = new ArrayList<>();
    /**
     * 逐调用用量记录(spike · workbuddy T1-23 借鉴:原始粒度先行)。
     *
     * <p>与 {@code compactions} 一样是"结构性"数据 —— 压缩/回退/清空重建转写时必须一并
     * 重发,否则被压缩掉的历史里那些用量就永久丢了(聚合视图再也无法反推)。
     * 这是一条<b>必须显式维护</b>的不变量:每次 {@code transcript} 重建都要带上它。</p>
     */
    private final List<UsageRecord> usages = new ArrayList<>();
    /**
     * 与 {@link #usages} 一一对应的消息锚点：记录该条 usage 产生时 {@code messages.size()}。
     * 结构性重建（compact/rewind/reset）按锚点把 usage 行重新交织到消息之间，保持原始时序；
     * 否则所有 usage 行会被堆到文件最前，既丢失与消息的先后关系，也可能挤掉 /sessions 的首条摘要。
     */
    private final List<Integer> usageAnchors = new ArrayList<>();
    /** 转写的完整文本行(compaction 行 + usage 行 + 消息行),追加后整体重写落盘(不含 session_meta 头)。 */
    private final List<String> transcript = new ArrayList<>();
    /** session_meta 首行(JSON 文本):provider/model/createdAt,resume 恢复模型用(notes/14 D3)。 */
    private String meta;

    private Session(String sessionId, Path transcriptFile) {
        // R454:顺手清理崩溃残留的 .tmp(惰性,失败静默)
        this.sessionId = sessionId;
        this.transcriptFile = transcriptFile;
        cleanupStaleTmpFiles();
    }

    /**
     * 基于当前工作目录新建会话(转写文件按项目隔离)。
     *
     * <p>会创建 {@code ~/.jcc/projects/<cwd-safe>/} 目录(已存在则无操作),
     * 但<u>不会</u>立即创建转写文件本身——首次 {@link #add(Message)} 或
     * {@link #writeMeta(String)} 时才落盘。因此新建会话后立刻退出,
     * 磁盘上不会出现空的 jsonl 文件。
     *
     * @param cwd 当前工作目录;会先做 {@code toAbsolutePath().normalize()},
     *            因此传相对路径或含 {@code .}/{@code ..} 的路径也是安全的
     * @return 空会话(消息列表为空,meta 为 null)
     * @throws IOException 目录创建失败(如无写权限、路径被文件占用)
     */
    public static Session create(Path cwd) throws IOException {
        String id = UUID.randomUUID().toString();
        Path file = transcriptPathFor(id, cwd);
        Files.createDirectories(file.getParent());
        return new Session(id, file);
    }

    /**
     * 基于转写文件路径直接打开已有会话(不新建、不读盘;测试与工具使用)。
     *
     * <p>会话 id 由文件名推导:去掉末尾的 {@code .jsonl} 后缀(若有)。
     * 本方法<u>不校验文件是否存在</u>,也不读取内容,因此永远不会因文件问题抛异常。
     *
     * @param transcriptFile 转写文件路径;为 {@code null} 会在
     *                       {@code getFileName()} 处抛 {@link NullPointerException}
     * @return 一个空的内存会话对象,其 {@link #transcriptFile()} 为给定路径
     */
    public static Session open(Path transcriptFile) {
        String fileName = transcriptFile.getFileName().toString();
        String id = fileName.endsWith(".jsonl") ? fileName.substring(0, fileName.length() - 6) : fileName;
        return new Session(id, transcriptFile);
    }

    /**
     * 从 JSONL 恢复会话(notes/10:resume;notes/12:压缩点一并恢复)。
     *
     * <p>逐行解析,按 {@code type} / {@code role} 分派:
     * {@code session_meta} 行原文存入 meta,{@code compaction} 行解析成压缩点,
     * {@code role} 为 {@code user}/{@code assistant} 的行解析成 {@link Message};
     * 其余行(未知 type)保留原文但不解析,以免将来新格式的行被静默丢弃。
     *
     * <p><b>容错</b>:单行 JSON 解析失败只跳过该行,不中断整体恢复——
     * 一行损坏不该导致整个历史会话不可用。
     *
     * @param transcriptFile 转写文件路径;必须已存在
     * @return 已加载历史消息与压缩点的会话;其 {@code transcript} 与原文件逐行对应,
     *         下次落盘时会把未识别行一并写回
     * @throws IOException 文件不存在(消息为 {@code "会话文件不存在: <路径>"}),或读取失败
     */
    public static Session resume(Path transcriptFile) throws IOException {
        if (!Files.exists(transcriptFile)) {
            throw new IOException("会话文件不存在: " + transcriptFile);
        }
        Session session = open(transcriptFile);
        int lineIndex = 0;
        // 审查批次 8 严重 1:原用 Files.readAllLines,把整个转写先物化成 List<String>
        // 再逐行解析 —— 峰值内存约为文件体积的两倍(原始行 + 解析后的节点)。
        // 长会话或含 base64 图片时足以 OOM,且 OOM 发生在读取阶段、连坏行降级
        // (notes/52)都来不及生效。改为流式逐行读,内存降到单行量级。
        try (java.io.BufferedReader reader =
                     Files.newBufferedReader(transcriptFile, StandardCharsets.UTF_8)) {
            String raw;
            while ((raw = reader.readLine()) != null) {
                lineIndex++;
                String trimmed = raw.strip();
                if (trimmed.isEmpty()) {
                    continue;
                }
                try {
                    JsonNode node = MAPPER.readTree(trimmed);
                    String type = node.path("type").asText("");
                    if ("session_meta".equals(type)) {
                        session.meta = trimmed;
                        continue;
                    }
                    if ("compaction".equals(type)) {
                        session.compactions.add(new CompactionRecord(
                                node.path("summary").asText(""),
                                node.path("preservedMessages").asInt(0)));
                        session.transcript.add(trimmed);
                        continue;
                    }
                    if ("usage".equals(type)) {
                        // 逐调用用量行:必须解析进 usages,否则压缩重建转写时会被丢掉
                        // (未知 type 的行走下面的"保留原文"分支,但那条路不会重发)
                        session.usages.add(UsageRecord.fromJson(node));
                        session.usageAnchors.add(session.messages.size());
                        session.transcript.add(trimmed);
                        continue;
                    }
                    String role = node.path("role").asText("");
                    if ("user".equals(role) || "assistant".equals(role)) {
                        session.messages.add(parseMessage(node));
                        session.transcript.add(trimmed);
                    }
                    // session_meta 等其他行:保留原文但不解析(避免丢失)
                    else {
                        session.transcript.add(trimmed);
                    }
                } catch (Exception e) {
                    // 坏行跳过+警告(notes/52):不中断恢复,打印行号与原因便于排查。
                    // lineIndex 已在循环开头自增,此处直接用它即可(审查 §2.31 修正 off-by-one)
                    System.err.println("[警告] 会话文件第 " + lineIndex + " 行解析失败,已跳过: "
                            + e.getMessage() + " 内容: " + (trimmed.length() > 80
                            ? dev.jclaudecode.tool.TruncateService.safeCut(trimmed, 80) + "…" : trimmed));
                }
            }
        }
        int repaired = repairOrphanToolUses(session);
        if (repaired > 0) {
            System.err.println("[提示] 恢复的会话里有 " + repaired
                    + " 个没有结果的 tool_use,已补占位结果(上次很可能是在执行工具时被中断的)");
        }
        // R515:resume 的磁盘状态与内存一致(修复只在内存),账本按磁盘初始化 ——
        // 后续 add 走 O(1) 追加,长会话恢复后不再每条消息全量重写。
        session.flushedTranscriptLines = session.transcript.size();
        session.flushedMeta = session.meta;
        session.flushedFileExists = true;
        return session;
    }

    /**
     * 补齐历史里"没有配对结果"的 tool_use(审查 §2.16,round 489)。
     *
     * <p><b>为什么会缺</b>:{@code AgentLoop} 先把 assistant(含 tool_use)落盘,再去执行工具,
     * 执行完才落盘 tool_result。进程在这两步之间被 kill(长命令期间强关终端、断电),
     * 转写文件里就留下一条"发出去但没结果"的 tool_use。
     *
     * <p><b>不补会怎样</b>:Anthropic 要求 {@code tool_use} 必须紧跟配对的
     * {@code tool_result},违反直接 400,且 400 不重试 —— 于是这个会话<b>再也用不了</b>。
     * 此前只有"本轮新产出"的孤儿会被 {@code AgentLoop} 回填,恢复出来的历史没人管。
     *
     * <p><b>为什么只改内存不落盘</b>:补出来的是占位结果,不是真实历史;写回转写文件会
     * 让"被中断"这个事实再也看不出来。留在内存里则每次 resume 都会重算(幂等),
     * 后续 {@link #compact} 重写转写文件时自然带上。
     *
     * @param session 已加载完历史消息的会话
     * @return 补齐的 tool_use 个数;0 表示历史本身完整
     */
    private static int repairOrphanToolUses(Session session) {
        int oldSize = session.messages.size();
        List<Message> rebuilt = new ArrayList<>(oldSize);
        int[] boundary = new int[oldSize + 1];
        java.util.LinkedHashSet<String> pending = new java.util.LinkedHashSet<>();
        int repaired = 0;
        int index = 0;
        for (Message message : session.messages) {
            if (message.role() == Role.ASSISTANT) {
                // 进入下一条 assistant 时,上一批还没结果的 tool_use 已经是孤儿
                if (!pending.isEmpty()) {
                    rebuilt.add(new Message(Role.USER, errorResultsFor(pending)));
                    repaired += pending.size();
                    pending.clear();
                }
                boundary[index++] = rebuilt.size();
                rebuilt.add(message);
                for (ContentBlock block : message.content()) {
                    if (block instanceof ContentBlock.ToolUse toolUse) {
                        pending.add(toolUse.id());
                    }
                }
            } else {
                boundary[index++] = rebuilt.size();
                rebuilt.add(message);
                for (ContentBlock block : message.content()) {
                    if (block instanceof ContentBlock.ToolResult result) {
                        pending.remove(result.toolUseId());
                    }
                }
            }
        }
        // 最后一条 assistant 的 tool_use 没有后续结果(最常见的"执行中被杀"形态)
        if (!pending.isEmpty()) {
            rebuilt.add(new Message(Role.USER, errorResultsFor(pending)));
            repaired += pending.size();
        }
        boundary[oldSize] = rebuilt.size();
        if (repaired == 0) {
            return 0;
        }
        // 第 68 批：占位 tool_result 消息会改变消息下标，usage 锚点必须随旧边界一起前移，
        // 否则恢复后的转写在 compact 重建时会把 usage 行排到占位结果之前。
        while (session.usageAnchors.size() < session.usages.size()) {
            session.usageAnchors.add(0);
        }
        for (int u = 0; u < session.usageAnchors.size(); u++) {
            int oldAnchor = Math.max(0, Math.min(session.usageAnchors.get(u), oldSize));
            session.usageAnchors.set(u, Math.min(boundary[oldAnchor], rebuilt.size()));
        }
        session.messages.clear();
        session.messages.addAll(rebuilt);
        return repaired;
    }

    /** 为每个未配对的 tool_use 生成一条"已中断"的占位结果(模型能读懂并据此重试)。 */
    private static List<ContentBlock> errorResultsFor(java.util.LinkedHashSet<String> toolUseIds) {
        List<ContentBlock> results = new ArrayList<>(toolUseIds.size());
        for (String id : toolUseIds) {
            results.add(ContentBlock.ToolResult.error(id,
                    "(该工具调用没有留下结果:上次会话可能在它执行期间被中断)"));
        }
        return results;
    }

    /**
     * 从 JSON node 解析 Message(简化版,仅处理 text/tool_use/tool_result)。
     *
     * @param node 单行 JSON 对象,期望含 {@code role} 与 {@code content} 数组
     * @return 解析出的消息;未知块类型被丢弃,role 非 "user" 一律按 assistant 处理
     */
    private static Message parseMessage(JsonNode node) {
        String role = node.path("role").asText();
        var blocks = new ArrayList<ContentBlock>();
        JsonNode content = node.path("content");
        if (content.isArray()) {
            for (JsonNode block : content) {
                String type = block.path("type").asText("");
                switch (type) {
                    case "text" -> blocks.add(new ContentBlock.Text(block.path("text").asText("")));
                    case "tool_use" -> blocks.add(ContentBlock.ToolUse.withInput(
                            block.path("id").asText(), block.path("name").asText(), block.path("input")));
                    case "image" -> blocks.add(new ContentBlock.Image(
                            block.path("source").path("media_type").asText(""),
                            block.path("source").path("data").asText(""),
                            block.path("source_path").asText(null)));
                    case "tool_result" -> blocks.add(new ContentBlock.ToolResult(
                            block.path("tool_use_id").asText(), block.path("content").asText(""), block.path("is_error").asBoolean(false)));
                    // R543(P0-1)：读写必须对称。此前 switch 没有 thinking 分支，于是落盘的思考块
                    // 在 --resume 时被静默丢弃 —— 它反倒消除了“回传缺 signature”的症状（看起来能自愈），
                    // 代价是：① 写得出、读不回（/export 却能导出 [思考]）；② 一补上 signature 就必须同时
                    // 补这里，否则新存的签名块仍旧读不回来。redacted_thinking 同理。
                    case "thinking" -> blocks.add(new ContentBlock.Thinking(
                            block.path("thinking").asText(""),
                            block.hasNonNull("signature") ? block.path("signature").asText("") : null));
                    case "redacted_thinking" -> blocks.add(new ContentBlock.Redacted(
                            block.path("data").asText("")));
                    default -> {
                        // R544(P2-7 同口径)：未知块类型旧实现按 javadoc 声明静默丢弃，而同文件对
                        // 坏 JSON 行是 stderr 告警 —— 同为“读不回来的东西”，不该一个提示一个默默消失。
                        if (!type.isEmpty()) {
                            System.err.println("[警告] 会话里含未知内容块类型，已丢弃: " + type);
                        }
                    }
                }
            }
        } else if (content.isTextual()) {
            // R544(P2-7)：`{"role":"user","content":"纯文本"}` 是 Anthropic 合法形态（也是别的工具链
            // 产出的常见形态）。旧实现只处理 isArray → 这种行读成 0 块，再由
            // AgentLoop.normalizeMessages 整条丢弃（用户“恢复的会话少了几轮”且无告警）；
            // 而同文件 firstUserSnippet 明确声称兼容该形态 —— 同一个类里两个函数口径自相矛盾。
            blocks.add(new ContentBlock.Text(content.asText("")));
        }
        Role r = "user".equals(role) ? Role.USER : Role.ASSISTANT;
        return new Message(r, blocks);
    }

    /**
     * 推导转写文件路径:{@code ~/.jcc/projects/<cwd-key>/<sessionId>.jsonl}。
     *
     * @param sessionId 会话 id(UUID 字符串)
     * @param cwd       当前工作目录
     * @return 转写文件路径(总落在新键目录;旧键目录只会被兼容读,见类注释)
     */
    private static Path transcriptPathFor(String sessionId, Path cwd) {
        return ROOT.resolve("projects").resolve(projectKey(cwd)).resolve(sessionId + ".jsonl");
    }

    /**
     * 项目键(notes/380):可读 ASCII 前缀 + {@code -} + 绝对路径 SHA-256 前 16 位。
     *
     * <p>保留可读前缀是为了让人在 {@code ~/.jcc/projects/} 里能认出是哪个项目;
     * 哈希尾缀是为了让"仅非 ASCII 部分不同"的路径不再碰撞。前缀截尾 40 字符
     * 只为控制目录名长度,不影响唯一性(唯一性由哈希尾缀保证)。
     */
    public static String projectKey(Path cwd) {
        String abs = cwd.toAbsolutePath().normalize().toString();
        String readable = abs.replaceAll("[^A-Za-z0-9_.\\-]", "_");
        if (readable.length() > 40) {
            readable = readable.substring(readable.length() - 40);
        }
        return readable + "-" + sha256Hex(abs).substring(0, 16);
    }

    /** 旧项目键(逐字符净化):非 ASCII 会碰撞。仅用于兼容读既有会话目录。 */
    static String legacyProjectKey(Path cwd) {
        return cwd.toAbsolutePath().normalize().toString().replaceAll("[^A-Za-z0-9_.\\-]", "_");
    }

    private static String sha256Hex(String text) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException e) {
            // 任何合规 JVM 都有 SHA-256;真出现就是环境问题,明确抛出而不是静默降级
            throw new IllegalStateException("当前 JVM 不支持 SHA-256", e);
        }
    }

    /**
     * 读取本项目会话时要看的目录:新键目录在前;旧键目录与它不同且确实存在时追加在后。
     * 新目录不存在也返回(调用方遍历时会自然得到空结果)。
     */
    static List<Path> projectDirsFor(Path cwd) {
        return projectDirsFor(cwd, ROOT.resolve("projects"));
    }

    /** 测试接缝:projects 根可注入,测试不必碰真实 {@code ~/.jcc}。 */
    static List<Path> projectDirsFor(Path cwd, Path projectsRoot) {
        List<Path> dirs = new ArrayList<>();
        Path current = projectsRoot.resolve(projectKey(cwd));
        dirs.add(current);
        Path legacy = projectsRoot.resolve(legacyProjectKey(cwd));
        if (!legacy.equals(current) && Files.isDirectory(legacy)) {
            dirs.add(legacy);
        }
        return dirs;
    }

    /**
     * 追加消息:先入内存,再落盘。同步落盘,方法返回前数据已到文件系统。
     *
     * <p><b>落盘路径(R515)分两条</b>:磁盘状态与内存只差本条消息且 meta 未变时,
     * 走 <b>O(1) 追加</b>(单行 APPEND);否则全量原子重写(tmp + ATOMIC_MOVE 覆盖,
     * 语义与历史版本一致)。追加路径的取舍:进程恰好死在单行 write 中间会留下半行
     * 损坏 —— resume 对坏行按"跳过+警告"容错,任何一次全量重写都会清掉。
     * 不做批量/延迟刷新——"先落盘再进 API 循环"是刻意的选择,这样即使进程在
     * 模型调用过程中被杀,用户输入也不会丢。
     *
     * <p><b>失败行为</b>:写盘失败时抛 {@link IOException},但<u>消息已经进入内存列表</u>,
     * 即内存与磁盘会短暂不一致(内存有、磁盘无),且不会回滚。调用方
     * (如 {@code AgentLoop})应当把该异常当作"本轮持久化失败"上报,而不是假定消息已丢。
     *
     * @param message 待追加的消息;不允许为 {@code null}
     * @throws IOException 序列化或写盘失败(目录被删、磁盘满、无写权限等)
     */
    public synchronized void add(Message message) throws IOException {
        messages.add(message);
        transcript.add(MAPPER.writeValueAsString(message.toJsonNode()));
        flushTranscript();
    }

    /**
     * 追加一条逐调用用量记录（spike · workbuddy T1-23 借鉴）。
     *
     * <p><b>为什么写在会话转写上而不是另开一个文件</b>：与消息同文件才能保证"顺序与因果关系"
     * 存在同一处 —— 回看"哪一轮调用异常"时能直接对应到那一轮的消息。派生聚合视图另存
     * （见 {@link UsageLedger}），但它永远是本记录的派生，删掉可重建。</p>
     *
     * <p><b>落盘策略与 {@link #add(Message)} 完全一致</b>：先入内存再落盘，能 O(1) 追加就
     * 追加、否则全量原子重写。因此"进程死在单行 write 中间"的容错口径也一致
     * （resume 对坏行跳过+警告）。</p>
     *
     * <p><b>失败行为</b>：写盘失败抛 {@link IOException}，但记录已进内存、不回滚。
     * 调用方（{@code AgentLoop}）应把计量落盘失败当作"非致命"处理 ——
     * 计量失败不该打断用户正在做的任务。</p>
     *
     * @param record 待追加的用量记录；{@code null} 直接忽略
     * @throws IOException 序列化或写盘失败
     */
    public synchronized void addUsage(UsageRecord record) throws IOException {
        if (record == null) {
            return;
        }
        usages.add(record);
        usageAnchors.add(messages.size());
        transcript.add(MAPPER.writeValueAsString(usageNode(record)));
        flushTranscript();
    }

    /**
     * 用量记录 → JSONL 的一行。
     *
     * <p>{@code type=usage} 让它与 {@code session_meta} / {@code compaction} / 消息行
     * 在同一份转写里可区分；字段名与 {@link UsageRecord} 对齐。</p>
     *
     * @param record 一条用量记录
     * @return 该行的 JSON 节点
     */
    static ObjectNode usageNode(UsageRecord record) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "usage");
        node.put("source", record.source());
        node.put("input", record.inputTokens());
        node.put("output", record.outputTokens());
        node.put("cacheRead", record.cacheReadTokens());
        node.put("cacheCreation", record.cacheCreationTokens());
        if (record.providerId() != null && !record.providerId().isBlank()) {
            node.put("provider", record.providerId());
        }
        if (record.modelId() != null && !record.modelId().isBlank()) {
            node.put("model", record.modelId());
        }
        node.put("ts", record.epochMillis());
        return node;
    }

    /**
     * 清空会话(/clear,notes/304 D1,round 368):消息、转写行、压缩点全部清零并同步
     * 重写转写文件(文件保留、meta 行保留,JSONL 仍有效);压缩点随之丢弃——与 compact
     * 一样是"磁盘上永久丢失"的不可逆操作,由调用方负责向用户确认/提示。
     *
     * <p>与 {@link #compact(List, String)} 的差异:不保留任何消息、不追加压缩点行;
     * reset 后会话回到"空会话"状态,可继续 {@link #add(Message)} 正常落盘。
     *
     * <p><b>spike 起的一处有意例外(T1-23)</b>:逐调用<b>用量行不清</b>。理由是
     * {@code /clear} 的语义是"清上下文"而不是"清账" —— 若连计量一起丢掉,派生聚合视图
     * 就再也无法反推原始粒度(本 spike 要避免的正是这个)。因此本方法的"清空"范围是
     * 消息 + 压缩点 + 消息/压缩行,<b>不含</b> {@link #usages()}。</p>
     *
     * @throws IOException 转写文件重写失败(目录被删、磁盘满、无写权限等)
     */
    public synchronized void reset() throws IOException {
        messages.clear();
        compactions.clear();
        clampUsageAnchors(0);
        // spike(T1-23):usage 行**不清** —— /clear 的语义是"清上下文",不是"清账"。
        // 计量是"这个会话花了多少"的事实记录,连它一起丢掉就等于让派生聚合视图无法反推
        // (正是本 spike 要避免的"粒度不可逆丢失")。压缩点保持既有语义(随消息一起丢弃)。
        rebuildTranscriptWithUsages(false);
        markLedgerUnknown(); // R515:结构性变更,强制全量重写
        flushTranscript();
    }

    /**
     * 按"压缩点（可选）→ 消息与 usage 按锚点交织"重建 {@code transcript}（spike · T1-23）。
     *
     * <p>每次结构性重建转写时都必须调用它 —— 这是本机制最容易被漏掉的一环：
     * {@code compact} / {@code rewindTurns} / {@code reset} 三处都会重建转写，只要少了一处，
     * 那次重建之后被压缩掉的轮次里那些用量就永久丢了，而文件看起来仍然"正常"。</p>
     *
     * <p>usage 行不再统一堆到文件最前，而是按 {@link #usageAnchors} 放回其产生时的消息之间；
     * 锚点相同的多条 usage 保持原先后顺序，超出当前消息数的锚点落到文件末尾。</p>
     *
     * @param includeCompactions 是否重发既有压缩点行（reset 为 false，其余为 true）
     * @throws IOException 序列化失败（{@code JsonProcessingException} 是其子类）
     */
    private void rebuildTranscriptWithUsages(boolean includeCompactions) throws IOException {
        transcript.clear();
        if (includeCompactions) {
            for (CompactionRecord record : compactions) {
                transcript.add(MAPPER.writeValueAsString(compactionNode(record)));
            }
        }
        int u = 0;
        for (int m = 0; m <= messages.size(); m++) {
            while (u < usages.size() && anchorOf(u) <= m) {
                transcript.add(MAPPER.writeValueAsString(usageNode(usages.get(u))));
                u++;
            }
            if (m < messages.size()) {
                transcript.add(MAPPER.writeValueAsString(messages.get(m).toJsonNode()));
            }
        }
        while (u < usages.size()) {
            transcript.add(MAPPER.writeValueAsString(usageNode(usages.get(u))));
            u++;
        }
    }

    /** 第 {@code i} 条 usage 的消息锚点；历史数据缺锚点时按 0（文件最前）处理。 */
    private int anchorOf(int i) {
        return i < usageAnchors.size() ? usageAnchors.get(i) : 0;
    }

    /** 把所有 usage 锚点钳到 {@code max}（reset/rewind 删除尾部消息后调用）。 */
    private void clampUsageAnchors(int max) {
        for (int i = 0; i < usageAnchors.size(); i++) {
            if (usageAnchors.get(i) > max) {
                usageAnchors.set(i, max);
            }
        }
        while (usageAnchors.size() < usages.size()) {
            usageAnchors.add(0);
        }
    }

    /**
     * compact 后重算 usage 锚点：保留消息仍按其原下标先后计数，被压缩掉的历史消息不再占位。
     * 通过对象身份把 preserved 映射回旧 messages 下标（AutoCompactor 传的是尾段子列表）；
     * 若调用方传入了新构造的消息对象（测试样例），退回"尾段对齐"假设。
     */
    private void remapUsageAnchorsForCompact(List<Message> oldMessages, List<Message> preserved) {
        java.util.IdentityHashMap<Message, Integer> oldPos = new java.util.IdentityHashMap<>();
        for (int i = 0; i < oldMessages.size(); i++) {
            oldPos.put(oldMessages.get(i), i);
        }
        List<Integer> preservedOldIndexes = new ArrayList<>();
        boolean identityMapped = true;
        for (Message m : preserved) {
            Integer idx = oldPos.get(m);
            if (idx == null) {
                identityMapped = false;
                break;
            }
            preservedOldIndexes.add(idx);
        }
        if (!identityMapped) {
            preservedOldIndexes.clear();
            int start = Math.max(0, oldMessages.size() - preserved.size());
            for (int i = 0; i < preserved.size(); i++) {
                preservedOldIndexes.add(start + i);
            }
        }
        for (int i = 0; i < usages.size(); i++) {
            int oldAnchor = anchorOf(i);
            int newAnchor = 0;
            for (int oldIndex : preservedOldIndexes) {
                if (oldIndex < oldAnchor) {
                    newAnchor++;
                }
            }
            if (i < usageAnchors.size()) {
                usageAnchors.set(i, Math.min(newAnchor, preserved.size()));
            } else {
                usageAnchors.add(Math.min(newAnchor, preserved.size()));
            }
        }
        clampUsageAnchors(preserved.size());
    }

    /**
     * 会话回退(notes/322,学自 soloncode-ref SessionRewindService):删除"倒数第 {@code turns}
     * 个用户输入轮"及其之后的全部消息,并整体重写转写文件。
     *
     * <p><b>锚点口径</b>:用户输入轮 = user 消息且含 {@link ContentBlock.Text} 块;
     * 纯 tool_result 载体消息(只有 ToolResult 块的 user 消息)绝不作为锚点。
     * 切点天然在用户输入轮头部,保留侧的 tool_use/tool_result 配对因此天然完整
     * (不需要 soloncode-ref 的链式回溯模拟——本项目的消息序列里工具链必然整体位于
     * 一次用户输入之后)。</p>
     *
     * <p><b>落盘与不可逆性</b>:同步重写转写文件,被删消息在磁盘上永久丢失
     * (与 {@link #compact(List, String)} / {@link #reset()} 同一模型)。
     * 压缩点({@code compactions})不受回退影响,全部保留。</p>
     *
     * @param turns 回退的用户输入轮数;{@code <= 0} 视为无效直接返回 0;
     *              超过实际轮数时回退到空会话(清空全部消息)
     * @return 实际删除的消息条数;无可回退轮次时为 0
     * @throws IOException 转写文件重写失败
     */
    public synchronized int rewindTurns(int turns) throws IOException {
        if (turns <= 0 || messages.isEmpty()) {
            return 0;
        }
        int seen = 0;
        int anchor = -1;
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (isUserInputTurn(messages.get(i))) {
                seen++;
                if (seen == turns) {
                    anchor = i;
                    break;
                }
            }
        }
        if (anchor < 0) {
            anchor = 0; // 轮数超过实际:回退到空会话
        }
        int removed = messages.size() - anchor;
        messages.subList(anchor, messages.size()).clear();
        clampUsageAnchors(messages.size());
        rebuildTranscriptWithUsages(true);
        markLedgerUnknown(); // R515:结构性变更(回退重建),强制全量重写
        flushTranscript();
        return removed;
    }

    /** 是否为"用户输入轮"锚点:user 角色 + 至少一个 Text 块;纯 tool_result 载体不算。 */
    private static boolean isUserInputTurn(Message message) {
        if (message.role() != Role.USER) {
            return false;
        }
        for (ContentBlock block : message.content()) {
            if (block instanceof ContentBlock.Text) {
                return true;
            }
        }
        return false;
    }

    /**
     * 执行一次全量压缩(v0.2,notes/12):用 [保留消息] 替换会话消息,
     * 追加 compaction 压缩点行并重写转写文件(旧消息行丢弃)。
     *
     * <p><b>落盘时机与不可逆性</b>:同步落盘。压缩会<u>清空</u> {@code transcript} 再按
     * "全部压缩点 + 保留消息"重建,因此被压缩掉的历史消息行在磁盘上<b>永久丢失</b>,
     * 只留下摘要。这是压缩的本意(换取上下文空间),但意味着本操作不可逆,
     * 调用方应在压缩前确认摘要质量(如 {@code AgentLoop} 的压缩流程)。
     *
     * <p><b>失败行为</b>:写盘失败抛 {@link IOException},此时内存中的
     * {@code messages} / {@code compactions} / {@code transcript} <b>已被改写</b>且不会回滚,
     * 于是内存是压缩后的状态、磁盘仍是压缩前的状态。下次成功落盘会把压缩后的状态刷上去,
     * 因此不会损坏文件,但中间态下若进程退出,已压缩的历史会"复活"。
     *
     * @param preserved 压缩后保留的消息(通常是最近若干轮);会被拷进本会话,
     *                  调用方后续修改原列表不影响本会话
     * @param summary   压缩摘要文本;会写入 compaction 行,
     *                  并可通过 {@link #systemSummary()} 取回
     * @throws IOException 序列化或写盘失败
     */
    public synchronized void compact(List<Message> preserved, String summary) throws IOException {
        List<Message> oldMessages = new ArrayList<>(messages);
        remapUsageAnchorsForCompact(oldMessages, preserved);
        messages.clear();
        messages.addAll(preserved);
        compactions.add(new CompactionRecord(summary, preserved.size()));
        rebuildTranscriptWithUsages(true);
        markLedgerUnknown(); // R515:结构性变更(压缩重建),强制全量重写 ——
        // 行数可能恰好等于旧账本+1,纯计数判断会让 append 误触发并静默丢历史
        flushTranscript();
    }

    /**
     * 压缩记录 → compaction 行 JSON。
     *
     * @param record 一条压缩记录
     * @return {@code {"type":"compaction","summary":...,"preservedMessages":N}}
     */
    private static ObjectNode compactionNode(CompactionRecord record) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "compaction");
        node.put("summary", record.summary());
        node.put("preservedMessages", record.preservedMessages());
        return node;
    }

    /**
     * 写入/更新 session_meta 首行(notes/14 D3):新会话首行落盘,resume 读出作为默认模型;
     * 会内 /model 切换时更新。压缩重写自动保留。
     *
     * <p>本方法只替换内存里的 meta 串并整体重写文件,不做 JSON 校验,
     * 因此传入非法 JSON 会写进首行;{@code resume} 遇到无法解析的 meta 行会按"其它行"处理
     * (保留原文、不解析),不会崩。
     *
     * @param metaJson session_meta 行的完整 JSON 文本(由 {@code Cli.metaFor} 组装)
     * @throws IOException 写盘失败;此时 {@code meta} 已在内存中更新但磁盘未写入
     */
    public synchronized void writeMeta(String metaJson) throws IOException {
        this.meta = metaJson;
        flushTranscript();
    }

    /**
     * session_meta 首行(JSON 文本);无则 null。
     *
     * @return meta 行原文,或 {@code null}(新建会话尚未写 meta、或恢复的文件里本来就没有)
     */
    public String meta() {
        return meta;
    }

    /**
     * 原子落盘:meta 行(如有)+ 全量转写行写临时文件后 rename 替换(防进程中途崩溃导致半写)。
     *
     * @throws IOException 写临时文件失败,或 ATOMIC_MOVE 不被底层文件系统支持/
     *                     rename 失败(此时临时文件可能残留在同目录,后缀 {@code .tmp})
     */
    private void flushTranscript() throws IOException {
        // R515 快路径:磁盘状态与内存"只差最后一条消息行"且 meta 未变 → O(1) 追加,
        // 不再全量重写(长会话每条消息全量重写是 O(n²) 放大:10MB 转写每条消息重写 10MB)。
        // 结构性变更(compact/rewind/reset)会把账本置为"未知"强制全量重写 ——
        // **不能只靠计数失配兜底**:compact 是 clear 后整体重建,行数可能恰好等于
        // "账本+1"(如 5 行会话压成 1 标记 + 5 保留),纯计数判断会让 append 误触发,
        // 只追加末行、压缩标记与保留历史全部静默丢失(本轮推演发现,已用测试钉死)。
        // 两条路径产出的文件内容逐字节一致;追加路径的已知取舍见类注释(半行损坏窗口)。
        if (flushedFileExists
                && !transcript.isEmpty()
                && Files.exists(transcriptFile)
                && java.util.Objects.equals(flushedMeta, meta)
                && flushedTranscriptLines == transcript.size() - 1
                && endsWithLineSeparator(transcriptFile)) {
            // R517 整体审查补丁:快路径是进程内记账 + 裸 APPEND,两个进程(--resume 同会话)
            // 并发写会把转写写出双份/交织且记账分叉。追加前取独占锁:拿不到(另一进程持锁,
            // 或同 JVM 内另一 Session 实例)即退化全量重写 —— 宁慢不交错,与"后写者覆盖"口径统一。
            if (tryAppendLastLine(transcriptFile, transcript.get(transcript.size() - 1))) {
                flushedTranscriptLines = transcript.size();
                return;
            }
        }
        List<String> lines = new ArrayList<>(transcript.size() + 1);
        if (meta != null) {
            lines.add(meta);
        }
        lines.addAll(transcript);
        rewriteTranscript(lines);
        flushedTranscriptLines = transcript.size();
        flushedMeta = meta;
        flushedFileExists = true;
    }

    /**
     * 全量重写转写文件（唯一临时名 + ATOMIC_MOVE + 尽力取 sidecar 锁）。
     *
     * <p>R544(P2-5)：这是 B 批把原子写收口到 {@code PathSafety.atomicReplace} 后的**最后一处漏网**：
     * <ul>
     *   <li>旧写法用固定 {@code <name>.tmp}，那是**跳进程可预测的同一名字** —— 两个 {@code --resume}
     *       同会话的进程会写同一个临时文件，随后各自 ATOMIC_MOVE → 发布交错内容；</li>
     *   <li>更早一步：构造期的 {@code cleanupStaleTmpFiles} 会删掉另一进程**正在写**的 tmp，
     *       对侧 {@code Files.move} 就抛 NoSuchFileException（IOException）→ {@code add()} 失败；</li>
     *   <li>R517 的 sidecar 锁只覆盖 append 快路径；注释承诺的“拿不到锁即退化全量重写（宁慢不交错）”
     *       恰恰把落点交给了唯一**没上锁**的那条路径。</li>
     * </ul>
     * 现两条路径共用一把锁 + 唯一临时名；锁拿不到仍照写（不阻塞对话），因为唯一名已保证不互撞、
     * 不产坏文件。命名仍是 {@code <name>...tmp}，所以 {@code cleanupStaleTmpFiles} 与
     * {@code SessionJanitor} 的“同前缀 + .tmp 后缀”判据无需同步修改。
     */
    private void rewriteTranscript(List<String> lines) throws IOException {
        Path lockFile = transcriptFile.resolveSibling(transcriptFile.getFileName() + ".lock");
        // R548(P0):sidecar 锁的 FileChannel 同样可被中断标志打坏 —— 中断标志置位时
        // open() 抛 ClosedByInterruptException,而这一步发生在**落盘之前**,一抛就是
        // "内存已改、磁盘未写"。这把锁本就是"尽力而为"(下方注释自陈拿不到也不丢数据),
        // 故把整个取锁段降级为 best-effort:拿不到锁照写(唯一临时名已保证不互撞)。
        try {
            try (var ch = java.nio.channels.FileChannel.open(lockFile,
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.WRITE)) {
                try {
                    ch.tryLock(); // 失败/被占不阻塞:关闭 ch 即释放锁
                } catch (java.nio.channels.OverlappingFileLockException
                        | java.nio.channels.NonWritableChannelException
                        | IOException ignored) {
                    // 尽力而为的锁；拿不到也不能丢用户数据
                }
                writeTranscriptAtomically(lines);
            }
        } catch (java.nio.channels.ClosedByInterruptException interrupted) {
            // 线程带着中断标志进来(工具相位取消后的取消收尾路径):锁拿不到不是错误,
            // **落盘仍必须成功**,否则磁盘留下孤儿 tool_use。不清中断标志 —— 它属于
            // 调用方的取消语义,本方法只是不让它连带破坏持久化。
            writeTranscriptAtomically(lines);
        }
    }

    /**
     * 把转写行原子写入转写文件(不含取锁)。
     *
     * <p>抽成独立方法是为了让 {@link #rewriteTranscript} 的"取锁失败(含中断)"与
     * "正常取到锁"两条路径共用同一份落盘实现 —— 两条路径产出的文件必须逐字节一致。
     *
     * @param lines 转写行(不含 meta 行)
     * @throws IOException 写临时文件失败或原子移动失败
     */
    private void writeTranscriptAtomically(List<String> lines) throws IOException {
        // 行分隔符必须用系统值：旧写法 Files.write(List) 就是按 lineSeparator 写的，
        // 而本仓约定“两条路径产出的文件内容逐字节一致”（SessionResetTest 钉着这一点）。
        // 空列表必须产出 **0 字节**（Files.write(空) 就 是空的）；无脑 join+sep 会多写一个换行，
        // reset 后的空 flush 就会留下一个空行，下一次 add 变成两行 —— 实测踩到。
        String sep = System.lineSeparator();
        String body = lines.isEmpty() ? "" : String.join(sep, lines) + sep;
        dev.jclaudecode.tool.PathSafety.atomicReplace(transcriptFile, body);
    }

    /**
     * R517 审查补丁:对转写文件取独占写锁后追加一行。tryLock 拿不到锁(另一进程
     * --resume 打开持锁 / 同 JVM 另一个 Session 实例)或底层 IO 失败时返回 false,
     * 调用方据此退化全量重写,避免并发交织或半行残片。
     */
    private static boolean tryAppendLastLine(Path file, String line) {
        // 锁打在独立的 sidecar 文件上:Windows 上对数据文件本身持锁会连累全量重写路径的
        // ATOMIC_MOVE(rename 覆盖被 LockFileEx 锁定的目标会被拒),sidecar 锁完全不受影响。
        // 锁文件(0 字节 *.lock)留在会话目录,属可接受残留。
        Path lockFile = file.resolveSibling(file.getFileName() + ".lock");
        try (var ch = java.nio.channels.FileChannel.open(lockFile,
                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.WRITE)) {
            java.nio.channels.FileLock lock;
            try {
                lock = ch.tryLock();
            } catch (java.nio.channels.OverlappingFileLockException e) {
                lock = null; // 同 JVM 内另一实例已持锁
            }
            if (lock == null) {
                return false;
            }
            try {
                Files.writeString(file, line + System.lineSeparator(), StandardCharsets.UTF_8,
                        java.nio.file.StandardOpenOption.APPEND);
                return true;
            } finally {
                lock.release();
            }
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * R517(整体审查):磁盘文件末字节是否为换行符。append 快路径的前置条件之一 ——
     * 进程死在单行 append 中间会留下无终止符的半行 JSON;resume 把它当坏行跳过,
     * 但账本计数仍与内存一致,若不检查,下一条 add 会把新 JSON 直接拼在半行残片后,
     * 两行合并成非法行 —— 不止半行丢失,半行之后的第一条真实消息也被整行吞掉。
     * 末字节非换行(含空文件)时走全量重写,顺带清掉残片。
     */
    private static boolean endsWithLineSeparator(Path file) throws IOException {
        // R548(P0):刻意不用 FileChannel —— 它是**可中断 channel**,线程中断标志置位时
        // 连 size() 都会抛 ClosedByInterruptException。而 agent loop 在工具相位取消时
        // 正是用 interrupt() 通知执行线程(AgentLoop.cancelCurrentTurn),于是"取消一轮"
        // 会把紧随其后的会话落盘打坏:内存已 add、磁盘未写,assistant(tool_use) 落盘而
        // tool_result 没有 → 孤儿 tool_use + 中断标志残留 → 该线程后续每个 runOnce
        // 都在入口抛"用户中断",会话永久不可用。
        // RandomAccessFile 走 java.io(非 NIO channel),不受中断标志影响(实测)。
        // 语义完全等价:读末字节判 '\n';空文件仍返回 false。
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(file.toFile(), "r")) {
            long size = raf.length();
            if (size == 0) {
                return false;
            }
            // System.lineSeparator 在 Windows 是 "\r\n",末字节 '\n' 即完整终止符
            raf.seek(size - 1);
            return raf.read() == '\n';
        }
    }

    // R515:磁盘同步账本(append 快路径的条件记录)。
    // flushedTranscriptLines = 磁盘上已有的消息/压缩点行数(不含 meta);-1 = 未知(强制全量重写);
    // flushedMeta = 磁盘 meta 行原文(null 对 null = 双方都没有 meta 行);
    // flushedFileExists = 磁盘上是否确认有转写文件。仅本进程维护;同一文件开两个 Session
    // 实例本就是"后写者全量覆盖"的既有口径,账本不改变这一点。
    // 结构性变更(compact/rewind/reset)必须调 {@link #markLedgerUnknown()} 显式置未知 ——
    // 它们重建 transcript,行数可能与旧账本巧合一致,纯计数判断不可靠。
    private int flushedTranscriptLines = -1;
    private String flushedMeta;
    private boolean flushedFileExists;

    /** R515:结构性变更后把账本置为未知,强制下一次 flush 走全量重写。 */
    private void markLedgerUnknown() {
        flushedTranscriptLines = -1;
        flushedFileExists = false;
    }

    /** R515 测试接缝:当前账本记录的磁盘行数(append 快路径的行为观测用)。 */
    int flushedTranscriptLinesForTest() {
        return flushedTranscriptLines;
    }

    /**
     * R460:会话备注名(meta 行的 {@code name} 字段)。未设置返回 {@code null}。
     */
    public synchronized String displayName() {
        if (meta == null) {
            return null;
        }
        try {
            return MAPPER.readTree(meta).path("name").asText(null);
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * R460:重命名会话(改写 meta 行的 {@code name} 字段并落盘)。
     *
     * @throws IOException meta 缺失(未落盘过的会话)或写入失败
     */
    public synchronized void rename(String name) throws IOException {
        if (meta == null) {
            throw new IOException("会话尚无 meta 行(未落盘),无法命名");
        }
        com.fasterxml.jackson.databind.node.ObjectNode node =
                (com.fasterxml.jackson.databind.node.ObjectNode) MAPPER.readTree(meta);
        node.put("name", name);
        meta = node.toString();
        flushTranscript();
    }

    /**
     * R460:软删除——文件改名为 {@code <id>.jsonl.deleted-<时间戳>},不再出现在
     * listSessions(过滤 {@code .jsonl} 后缀);不做物理删除,恢复=手工去掉后缀。
     */
    public synchronized Path softDelete() throws IOException {
        Path target = transcriptFile.resolveSibling(
                transcriptFile.getFileName() + ".deleted-" + System.currentTimeMillis());
        Files.move(transcriptFile, target);
        return target;
    }

    /**
     * R460:按 id 前缀在本项目的会话里查找(唯一命中返回,0 或多个命中返回 null)。
     */
    public static Session findByPrefix(Path cwd, String prefix) throws IOException {
        if (prefix == null || prefix.isBlank()) {
            return null;
        }
        return findByPrefix(listSessions(cwd), prefix);
    }

    /** R460:列表注入版(测试接缝)。 */
    public static Session findByPrefix(List<Path> files, String prefix) throws IOException {
        if (prefix == null || prefix.isBlank()) {
            return null;
        }
        List<Path> hits = new ArrayList<>();
        for (Path file : files) {
            if (file.getFileName().toString().startsWith(prefix)) {
                hits.add(file);
            }
        }
        if (hits.size() != 1) {
            return null;
        }
        return resume(hits.get(0));
    }

    /**
     * R460:单行摘要(id 前 8 + 名字或首条用户消息摘要 + 修改时间),供 /sessions 列表。
     *
     * <p><b>第 16 批(OPEN-ITEMS §2.25)</b>:旧实现这里直接 {@code resume(file)} 只为拿
     * {@code displayName()},带来三重副作用/放大:① 整读整个转写(消息/压缩点全量解析进内存);
     * ② 触发 {@code repairOrphanToolUses} 占位修复并向 stderr 打「[提示] …」,以及坏行
     * 「[警告] 会话文件第 N 行解析失败」; ③ 构造器 {@code cleanupStaleTmpFiles} 在「列个表」
     * 时顺手删 .tmp 文件。现改为只流式读转写头部找 {@code session_meta} 的 name
     * ({@link #readMetaNameOnly}),找不到再回落 {@link #firstUserSnippet}（跳过 usage 行，最多 60 条用户候选 / 5000 条非 usage 行）;
     * 不调用 {@code resume} → 零删除副作用、零 stderr 噪声、不整读大文件。
     */
    public static String summaryLine(Path file) {
        String id = file.getFileName().toString();
        if (id.endsWith(".jsonl")) {
            id = id.substring(0, id.length() - ".jsonl".length());
        }
        String label;
        try {
            label = readMetaNameOnly(file);
            if (label == null || label.isBlank()) {
                label = firstUserSnippet(file);
            }
        } catch (IOException e) {
            label = "(读取失败)";
        }
        String time;
        try {
            time = java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm")
                    .withZone(java.time.ZoneId.systemDefault())
                    .format(Files.getLastModifiedTime(file).toInstant());
        } catch (IOException e) {
            time = "--";
        }
        String shown = label == null || label.isBlank() ? "(无备注)" : label;
        shown = shown.length() > 40 ? dev.jclaudecode.tool.TruncateService.safeCut(shown, 40) + "…" : shown;
        return id.substring(0, Math.min(8, id.length())) + "  " + time + "  " + shown;
    }

    /**
     * 读摘要时只扫转写头部这么多行找 {@code session_meta}（本仓落盘恒把 meta 写首行,
     * 留 20 行余量兼容外部/夹具文件；避免为找 meta 把超大旧文件整读一遍）。
     */
    private static final int SUMMARY_META_SCAN_LINES = 20;

    /**
     * 只读转写头部取 {@code session_meta} 的 {@code name}（供 {@link #summaryLine}）。
     *
     * <p>不调用 {@link #resume}：不整读全文件、不触发 {@code repairOrphanToolUses} 与
     * stderr 告警、也不触发构造器的 {@code cleanupStaleTmpFiles} 删除副作用。
     *
     * @param file 转写文件路径
     * @return meta 行的 name 文本；无 meta 行或 meta 无 name 时返回 null
     * @throws IOException 文件打不开 / 读取失败（与旧 resume 的「(读取失败)」口径一致）
     */
    private static String readMetaNameOnly(Path file) throws IOException {
        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String line;
            int seen = 0;
            while (seen++ < SUMMARY_META_SCAN_LINES && (line = reader.readLine()) != null) {
                if (!line.contains("\"session_meta\"")) {
                    continue;
                }
                try {
                    JsonNode node = MAPPER.readTree(line);
                    if ("session_meta".equals(node.path("type").asText(""))) {
                        return node.path("name").asText(null);
                    }
                } catch (IOException ignored) {
                    // 坏行跳过,继续找 meta（与 resume 的坏行容错同口径）
                }
            }
        }
        return null;
    }

    /** 首条用户消息的文本摘要（跳过 usage 行，最多 60 条用户候选 / 5000 条非 usage 行；找不到返回 null）。 */
    private static String firstUserSnippet(Path file) {
        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String line;
            int candidates = 0;
            int total = 0;
            while ((line = reader.readLine()) != null) {
                // usage 行直接跳过、不占任何行数预算：压缩/回退后大量历史 usage 行可能先于
                // 保留消息出现，旧实现按总行数截断会让 /sessions 退化成(无备注)。
                if (line.contains("\"type\":\"usage\"") || line.contains("\"type\": \"usage\"")) {
                    continue;
                }
                if (++total > 5000) {
                    break; // 防病态大文件：只看头部足够找到首条用户消息
                }
                if (!line.contains("\"role\":\"user\"") && !line.contains("\"role\": \"user\"")) {
                    continue;
                }
                if (++candidates > 60) {
                    break;
                }
                try {
                    JsonNode node = MAPPER.readTree(line);
                    // 审查修复:兼容三种行形态 —— 本仓 Session.add 写的是平铺的
                    // {"role":...,"content":[...]}(Message.toJsonNode);外部来源/夹具可能是
                    // {"message":{"content":[...]}} 包裹形态(Claude Code 风格);更老的实现
                    // 还有 {"content":"纯文本"} 字符串形态。此前只读包裹层,真实转写永远
                    // 取不到首条用户消息,/sessions 恒显示"(无备注)"
                    JsonNode content = node.path("content");
                    // 平铺层既可能是块数组也可能是字符串;两者都不是才去看包裹层
                    if (!content.isArray() && !content.isTextual()) {
                        content = node.path("message").path("content");
                    }
                    if (content.isTextual()) {
                        String text = content.asText("").strip();
                        if (!text.isEmpty()) {
                            return text;
                        }
                        continue; // 空串看下一行
                    }
                    for (JsonNode block : content) {
                        if ("text".equals(block.path("type").asText(""))) {
                            String text = block.path("text").asText("").strip();
                            if (!text.isEmpty()) {
                                return text;
                            }
                        }
                    }
                } catch (IOException ignored) {
                    // 解析失败继续下一行
                }
            }
        } catch (IOException ignored) {
            // 读取失败返回 null
        }
        return null;
    }

    /**
     * R454(G82):清理本会话目录里崩溃残留的 {@code .tmp} 文件(上次进程在 write 与
     * ATOMIC_MOVE 之间被杀时留下)。只删"同前缀 + .tmp 后缀"的文件,惰性触发
     * (构造会话时顺手清理,不引入后台线程);失败静默——残留只是垃圾,清理失败
     * 不影响会话功能。
     */
    private void cleanupStaleTmpFiles() {
        try {
            Path dir = transcriptFile.getParent();
            if (dir == null || !Files.isDirectory(dir)) {
                return;
            }
            String prefix = sessionId + ".jsonl";
            try (var stream = Files.list(dir)) {
                stream.filter(p -> {
                    String name = p.getFileName().toString();
                    return name.startsWith(prefix) && name.endsWith(".tmp");
                }).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {
                        // 清理失败不影响会话
                    }
                });
            }
        } catch (Exception ignored) {
            // 惰性清理,失败静默
        }
    }

    /**
     * 扫描指定项目的会话列表(返回最近的会话文件,按修改时间降序)。
     *
     * <p>项目目录不存在时返回空列表(而非抛异常)——"这个项目还没有会话"是正常状态,
     * 不该让 {@code --resume} 因此失败。
     * 排序时若某个文件的修改时间读取失败,则把它与相邻文件视为相等(返回 0),
     * 以保持比较器的自反性(返回任意非零值可能让某些排序算法抛
     * {@code IllegalArgumentException: Comparison method violates its general contract})。
     *
     * @param cwd 当前工作目录;用于推导项目目录(新键目录 + 旧键目录兼容读)
     * @return {@code .jsonl} 文件路径列表,按最后修改时间降序;无会话时为空列表
     * @throws IOException 项目目录存在但无法列出(如无读权限)
     */
    public static List<Path> listSessions(Path cwd) throws IOException {
        return listSessions(cwd, ROOT.resolve("projects"));
    }

    /** 测试接缝:projects 根可注入(生产路径 {@link #listSessions(Path)})。 */
    static List<Path> listSessions(Path cwd, Path projectsRoot) throws IOException {
        List<Path> all = new ArrayList<>();
        for (Path dir : projectDirsFor(cwd, projectsRoot)) {
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (var stream = Files.list(dir)) {
                stream.filter(p -> p.toString().endsWith(".jsonl")).forEach(all::add);
            }
        }
        all.sort((a, b) -> {
            try {
                return Long.compare(Files.getLastModifiedTime(b).toMillis(),
                        Files.getLastModifiedTime(a).toMillis());
            } catch (IOException e) {
                return 0;
            }
        });
        return all;
    }

    /**
     * 全部压缩摘要拼成 system 前置文本(notes/12 §2 D5:摘要前置 system,Claude Code 权威做法)。
     * 无压缩记录时返回 null。
     *
     * @return 形如 {@code "【早期上下文摘要 1/2】\n<摘要>\n..."} 的文本;
     *         无压缩记录时返回 {@code null}(调用方便于用 {@code null} 判断是否要前置)
     */
    public String systemSummary() {
        if (compactions.isEmpty()) {
            return null;
        }
        // 审查 §2.26(round 490):只返回<b>最新</b>一条摘要。
        // 每次压缩都把上一次的摘要作为"prior summary"喂给总结模型
        // (见 AutoCompactor.buildSummaryPrompt),所以最新一条天然是累积结果;
        // 把全部记录拼起来既重复又自相矛盾,还会随压缩次数线性膨胀
        // (每条上限 4k token),把上下文预算白白吃掉。
        // 转写文件仍保存全部记录 —— 那是历史,这里是喂给模型的那一份。
        CompactionRecord latest = compactions.get(compactions.size() - 1);
        return "【早期上下文摘要 " + compactions.size() + "/" + compactions.size() + "】"
                + System.lineSeparator() + latest.summary() + System.lineSeparator();
    }

    /**
     * 会话 id(UUID,或由转写文件名推导)。
     *
     * @return 会话 id 字符串
     */
    public String sessionId() {
        return sessionId;
    }

    /**
     * 转写文件路径。
     *
     * @return 本会话的 JSONL 文件路径;文件可能尚未创建(新建会话尚未落盘时)
     */
    public Path transcriptFile() {
        return transcriptFile;
    }

    /**
     * 转写行快照(包可见,round 255):供同包测试断言坏行/未识别行保留(notes/195 G-c)。
     *
     * @return transcript 只读视图
     */
    List<String> transcriptLines() {
        return List.copyOf(transcript);
    }

    /**
     * 内存中的消息列表(不可修改视图,按产生顺序)。
     *
     * @return 不可修改视图;与内部列表共享底层数据,
     *         因此并发写入时遍历可能抛 {@link java.util.ConcurrentModificationException}
     */
    public List<Message> messages() {
        return Collections.unmodifiableList(messages);
    }

    /**
     * 压缩点列表(按时间序)。
     *
     * @return 不可修改视图;无压缩时为空列表(永不返回 {@code null})
     */
    public List<CompactionRecord> compactions() {
        return Collections.unmodifiableList(compactions);
    }

    /**
     * 逐调用用量记录（按产生顺序，spike · T1-23）。
     *
     * <p>这是"计量"的<b>原始粒度</b>来源：派生聚合视图（{@link UsageLedger}）由它算出，
     * 且必须随时可由它重建 —— 不要在本方法之外另行维护聚合值。</p>
     *
     * @return 不可修改视图;无记录时为空列表(永不返回 {@code null})
     */
    public List<UsageRecord> usages() {
        return Collections.unmodifiableList(usages);
    }

    /**
     * 一次压缩的记录:摘要文本 + 压缩后保留的消息条数。
     *
     * @param summary           压缩摘要文本
     * @param preservedMessages 压缩后保留下来的消息条数(仅用于展示/诊断,不参与会话重建)
     */
    public record CompactionRecord(String summary, int preservedMessages) {
    }
}
