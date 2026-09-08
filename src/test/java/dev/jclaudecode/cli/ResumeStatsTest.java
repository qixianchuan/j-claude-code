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

    /** 会话龄计算(notes/107 D1):新文件应为 0 天。 */
    @Test
    void sessionAgeDaysFreshFileIsZero() throws IOException {
        Path f = tmpDir.resolve("s.jsonl");
        Files.writeString(f, """
                {"type":"session_meta","provider":"test","model":"test-model"}
                """, StandardCharsets.UTF_8);
        assertEquals(0L, Cli.sessionAgeDays(f), "刚创建的文件会话龄应为 0 天");
    }

    /** 会话龄计算:旧 mtime 文件应 >0 天(notes/107 D1)。 */
    @Test
    void sessionAgeDaysOldFileIsPositive() throws IOException {
        Path f = tmpDir.resolve("s.jsonl");
        Files.writeString(f, """
                {"type":"session_meta","provider":"test","model":"test-model"}
                """, StandardCharsets.UTF_8);
        // 把 mtime 回拨 40 天
        Files.setLastModifiedTime(f, java.nio.file.attribute.FileTime.fromMillis(
                System.currentTimeMillis() - 40L * 86_400_000L));
        assertTrue(Cli.sessionAgeDays(f) >= 39, "40 天前修改的文件会话龄应约 40 天");
    }

    /** 会话龄计算:文件不存在时返回 0 不抛异常(notes/107 D2)。 */
    @Test
    void sessionAgeDaysMissingFileReturnsZero() {
        assertEquals(0L, Cli.sessionAgeDays(tmpDir.resolve("nope.jsonl")), "不存在文件应返回 0");
    }
}
