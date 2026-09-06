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

    public static final Path ROOT = Path.of(System.getProperty("user.home"), ".jcc");

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final String sessionId;
    private final Path transcriptFile;
    private final List<Message> messages = new ArrayList<>();
    private final List<CompactionRecord> compactions = new ArrayList<>();
    /** 转写的完整文本行(compaction 行 + 消息行),追加后整体重写落盘(不含 session_meta 头)。 */
    private final List<String> transcript = new ArrayList<>();
    /** session_meta 首行(JSON 文本):provider/model/createdAt,resume 恢复模型用(notes/14 D3)。 */
    private String meta;

    private Session(String sessionId, Path transcriptFile) {
        this.sessionId = sessionId;
        this.transcriptFile = transcriptFile;
    }

    /** 基于当前工作目录新建会话(转写文件按项目隔离)。 */
    public static Session create(Path cwd) throws IOException {
        String id = UUID.randomUUID().toString();
        Path file = transcriptPathFor(id, cwd);
        Files.createDirectories(file.getParent());
        return new Session(id, file);
    }

    /** 基于转写文件路径直接打开已有会话(不新建;测试与工具使用)。 */
    public static Session open(Path transcriptFile) {
        String fileName = transcriptFile.getFileName().toString();
        String id = fileName.endsWith(".jsonl") ? fileName.substring(0, fileName.length() - 6) : fileName;
        return new Session(id, transcriptFile);
    }

    /** 从 JSONL 恢复会话(notes/10:resume;notes/12:压缩点一并恢复)。 */
    public static Session resume(Path transcriptFile) throws IOException {
        if (!Files.exists(transcriptFile)) {
            throw new IOException("会话文件不存在: " + transcriptFile);
        }
        Session session = open(transcriptFile);
        for (String line : Files.readAllLines(transcriptFile, StandardCharsets.UTF_8)) {
            String trimmed = line.strip();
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
                String role = node.path("role").asText("");
                if ("user".equals(role) || "assistant".equals(role)) {
                    session.messages.add(parseMessage(node));
                    session.transcript.add(trimmed);
                }
                // session_meta 等其他行:保留原文但不解析(避免丢失)
                else {
                    session.transcript.add(trimmed);
                }
            } catch (IOException e) {
                // 坏行跳过,不中断恢复
            }
        }
        return session;
    }

    /** 从 JSON node 解析 Message(简化版,仅处理 text/tool_use/tool_result)。 */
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
                    case "tool_result" -> blocks.add(new ContentBlock.ToolResult(
                            block.path("tool_use_id").asText(), block.path("content").asText(""), block.path("is_error").asBoolean(false)));
                }
            }
        }
        Role r = "user".equals(role) ? Role.USER : Role.ASSISTANT;
        return new Message(r, blocks);
    }

    private static Path transcriptPathFor(String sessionId, Path cwd) {
        String safe = cwd.toAbsolutePath().normalize().toString().replaceAll("[^A-Za-z0-9_.\\-]", "_");
        return ROOT.resolve("projects").resolve(safe).resolve(sessionId + ".jsonl");
    }

    /** 追加消息:先入内存,再整体原子写盘(防半写且保证历史持续累积,FR-04)。 */
    public synchronized void add(Message message) throws IOException {
        messages.add(message);
        transcript.add(MAPPER.writeValueAsString(message.toJsonNode()));
        flushTranscript();
    }

    /**
     * 执行一次全量压缩(v0.2,notes/12):用 [保留消息] 替换会话消息,
     * 追加 compaction 压缩点行并重写转写文件(旧消息行丢弃)。
     */
    public synchronized void compact(List<Message> preserved, String summary) throws IOException {
        messages.clear();
        messages.addAll(preserved);
        compactions.add(new CompactionRecord(summary, preserved.size()));
        transcript.clear();
        for (CompactionRecord record : compactions) {
            transcript.add(MAPPER.writeValueAsString(compactionNode(record)));
        }
        for (Message message : messages) {
            transcript.add(MAPPER.writeValueAsString(message.toJsonNode()));
        }
        flushTranscript();
    }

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
     */
    public synchronized void writeMeta(String metaJson) throws IOException {
        this.meta = metaJson;
        flushTranscript();
    }

    /** session_meta 首行(JSON 文本);无则 null。 */
    public String meta() {
        return meta;
    }

    /** 原子落盘:meta 行(如有)+ 全量转写行写临时文件后 rename 替换(防进程中途崩溃导致半写)。 */
    private void flushTranscript() throws IOException {
        List<String> lines = new ArrayList<>(transcript.size() + 1);
        if (meta != null) {
            lines.add(meta);
        }
        lines.addAll(transcript);
        Path tmp = transcriptFile.resolveSibling(transcriptFile.getFileName() + ".tmp");
        Files.write(tmp, lines, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
        Files.move(tmp, transcriptFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /** 扫描指定项目的会话列表(返回最近的会话文件,按修改时间降序)。 */
    public static List<Path> listSessions(Path cwd) throws IOException {
        String safe = cwd.toAbsolutePath().normalize().toString().replaceAll("[^A-Za-z0-9_.\\-]", "_");
        Path projectDir = ROOT.resolve("projects").resolve(safe);
        if (!Files.isDirectory(projectDir)) {
            return List.of();
        }
        try (var stream = Files.list(projectDir)) {
            return stream
                    .filter(p -> p.toString().endsWith(".jsonl"))
                    .sorted((a, b) -> {
                        try { return Long.compare(Files.getLastModifiedTime(b).toMillis(), Files.getLastModifiedTime(a).toMillis()); }
                        catch (IOException e) { return 0; }
                    })
                    .toList();
        }
    }

    /**
     * 全部压缩摘要拼成 system 前置文本(notes/12 §2 D5:摘要前置 system,Claude Code 权威做法)。
     * 无压缩记录时返回 null。
     */
    public String systemSummary() {
        if (compactions.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < compactions.size(); i++) {
            CompactionRecord record = compactions.get(i);
            sb.append("【早期上下文摘要 ").append(i + 1).append("/").append(compactions.size()).append("】")
                    .append(System.lineSeparator())
                    .append(record.summary())
                    .append(System.lineSeparator());
        }
        return sb.toString();
    }

    public String sessionId() {
        return sessionId;
    }

    public Path transcriptFile() {
        return transcriptFile;
    }

    public List<Message> messages() {
        return Collections.unmodifiableList(messages);
    }

    /** 压缩点列表(按时间序)。 */
    public List<CompactionRecord> compactions() {
        return Collections.unmodifiableList(compactions);
    }

    /** 一次压缩的记录:摘要文本 + 压缩后保留的消息条数。 */
    public record CompactionRecord(String summary, int preservedMessages) {
    }
}