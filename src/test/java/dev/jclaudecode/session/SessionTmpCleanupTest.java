package dev.jclaudecode.session;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R454(G82):崩溃残留的 .tmp 转写文件在 resume 会话时被惰性清理。
 * 直接构造转写文件(不碰真实的 ~/.jcc 根),模拟"write 与 ATOMIC_MOVE 之间被杀"的残留。
 */
class SessionTmpCleanupTest {

    @TempDir
    Path dir;

    @Test
    void staleTmpFileIsCleanedOnResume() throws Exception {
        Path transcript = dir.resolve("7e9e2b1e-bed6-417f-a763-4726c5d813e9.jsonl");
        Files.writeString(transcript,
                "{\"type\":\"session_meta\",\"provider\":\"anthropic\",\"model\":\"m\",\"cwd\":\""
                        + dir.toString().replace("\\", "\\\\") + "\"}\n");
        Path stale = transcript.resolveSibling(transcript.getFileName() + ".tmp");
        Files.writeString(stale, "garbage");
        assertTrue(Files.exists(stale), "前置:残留 .tmp 已就位");

        Session.resume(transcript);
        assertFalse(Files.exists(stale), "resume 后同前缀 .tmp 残留应被清理");

        // 别的会话文件的 .tmp 不受影响(只清同前缀)
        Path other = dir.resolve("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee.jsonl");
        Files.writeString(other, "{\"type\":\"session_meta\",\"provider\":\"anthropic\",\"model\":\"m\",\"cwd\":\"x\"}\n");
        Path otherStale = other.resolveSibling(other.getFileName() + ".tmp");
        Files.writeString(otherStale, "keep");
        Session.resume(transcript);
        assertTrue(Files.exists(otherStale), "只清理同前缀 .tmp,不误删他人文件");
    }
}
