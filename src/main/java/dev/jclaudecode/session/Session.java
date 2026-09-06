package dev.jclaudecode.session;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import dev.jclaudecode.model.Role;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * 会话:持有内存消息列表,并把每条消息以 API 形态逐行追加到 JSONL 转写文件。
 *
 * 学习依据:
 * - docs/notes/01:官方会话以 JSONL 存于 ~/.claude/projects/,支持 resume/fork;
 *   "先落盘再进 API 循环"保证中途被杀也能恢复。
 * - 存的是"发给模型时的形态"(role + content[]),回放时不需要二次翻译。
 */
public final class Session {

    public static final Path ROOT = Path.of(System.getProperty("user.home"), ".jcc");

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final String sessionId;
    private final Path transcriptFile;
    private final List<Message> messages = new ArrayList<>();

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

    /** 从 JSONL 恢复会话(notes/10:resume 策略)。 */
    public static Session resume(Path transcriptFile) throws IOException {
        if (!Files.exists(transcriptFile)) {
            throw new IOException("会话文件不存在: " + transcriptFile);
        }
        String fileName = transcriptFile.getFileName().toString();
        String sessionId = fileName.endsWith(".jsonl") ? fileName.substring(0, fileName.length() - 6) : fileName;
        Session session = new Session(sessionId, transcriptFile);
        // 逐行解析 JSONL → 重建 Message 列表
        for (String line : Files.readAllLines(transcriptFile, StandardCharsets.UTF_8)) {
            String trimmed = line.strip();
            if (trimmed.isEmpty()) continue;
            try {
                JsonNode node = MAPPER.readTree(trimmed);
                String role = node.path("role").asText("");
                if ("user".equals(role) || "assistant".equals(role)) {
                    // 简单解析:role + content 块(中立模型格式)
                    session.messages.add(parseMessage(node));
                }
                // session_meta 行跳过(未来可用)
            } catch (IOException e) {
                // 坏行跳过,不中断恢复
            }
        }
        return session;
    }

    /** 从 JSON node 解析 Message(简化版,仅处理 v0.1 的 text/tool_use/tool_result)。 */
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

    /** 追加消息:先入内存,再落盘(原子写入防半写,notes/09 学习)。 */
    public synchronized void add(Message message) throws IOException {
        messages.add(message);
        String line = MAPPER.writeValueAsString(message.toJsonNode());
        // 原子写入:先写临时文件,成功后 rename 替换(防进程中途崩溃导致半写)
        Path tmp = transcriptFile.resolveSibling(transcriptFile.getFileName() + ".tmp");
        Files.writeString(tmp, line + System.lineSeparator(), StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        Files.move(tmp, transcriptFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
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

    public String sessionId() {
        return sessionId;
    }

    public Path transcriptFile() {
        return transcriptFile;
    }

    public List<Message> messages() {
        return Collections.unmodifiableList(messages);
    }
}
