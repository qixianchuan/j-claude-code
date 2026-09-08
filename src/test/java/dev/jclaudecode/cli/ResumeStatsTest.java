package dev.jclaudecode.cli;

import dev.jclaudecode.session.Session;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Session resume 恢复统计测试(notes/58):
 * resume 后消息数和压缩次数可通过 Session API 获取。
 */
class ResumeStatsTest {

    @TempDir
    Path tmpDir;

    @Test
    void resumeShowsMessageAndCompactCounts() throws IOException {
        Path f = tmpDir.resolve("s.jsonl");
        Files.writeString(f, """
                {"type":"session_meta","provider":"test","model":"test-model"}
                {"role":"user","content":[{"type":"text","text":"你好"}]}
                {"role":"assistant","content":[{"type":"text","text":"世界"}]}
                """, StandardCharsets.UTF_8);
        Session s = Session.resume(f);
        assertEquals(2, s.messages().size(), "应恢复 2 条消息");
        assertEquals(0, s.compactions().size(), "无压缩记录");
    }

    @Test
    void resumeWithCompactionShowsCompactCount() throws IOException {
        Path f = tmpDir.resolve("s.jsonl");
        Files.writeString(f, """
                {"type":"session_meta","provider":"test","model":"test-model"}
                {"type":"compaction","summary":"摘要","preservedMessages":1}
                {"role":"user","content":[{"type":"text","text":"你好"}]}
                """, StandardCharsets.UTF_8);
        Session s = Session.resume(f);
        assertEquals(1, s.messages().size());
        assertEquals(1, s.compactions().size(), "应有 1 条压缩记录");
    }
}
