package dev.jclaudecode.session;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.jclaudecode.model.Message;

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
