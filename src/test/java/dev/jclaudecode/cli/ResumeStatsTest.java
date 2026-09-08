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

    /** cwd 不一致警告(notes/139 D3):meta cwd 与传入 cwd 不同 → 返回警告文本。 */
    @Test
    void cwdMismatchWarningShowsWhenDifferent() throws IOException {
        Path f = tmpDir.resolve("s.jsonl");
        Files.writeString(f, """
                {"type":"session_meta","provider":"test","model":"test-model","cwd":"/tmp/elsewhere"}
                """, StandardCharsets.UTF_8);
        Session s = Session.resume(f);
        String warn = Cli.cwdMismatchWarning(s, tmpDir);
        assertNotNull(warn, "目录不同应返回警告文本");
        assertTrue(warn.contains("该会话创建于 /tmp/elsewhere"), "警告应含 meta 记录目录: " + warn);
        assertTrue(warn.contains("当前目录不同"), "警告应说明目录不同: " + warn);
    }

    /** cwd 一致或无 cwd 字段(notes/139 D3):返回 null 不警告。 */
    @Test
    void cwdMismatchWarningNullWhenSameOrMissing() throws IOException {
        // 无 cwd 字段 → null
        Path f = tmpDir.resolve("s.jsonl");
        Files.writeString(f, """
                {"type":"session_meta","provider":"test","model":"test-model"}
                """, StandardCharsets.UTF_8);
        Session s = Session.resume(f);
        assertNull(Cli.cwdMismatchWarning(s, tmpDir), "无 cwd 字段不应警告");
        // cwd 与当前目录一致 → null
        Path f2 = tmpDir.resolve("s2.jsonl");
        Files.writeString(f2, """
                {"type":"session_meta","provider":"test","model":"test-model","cwd":"%s"}
                """.formatted(tmpDir.toAbsolutePath().normalize().toString()), StandardCharsets.UTF_8);
        Session s2 = Session.resume(f2);
        assertNull(Cli.cwdMismatchWarning(s2, tmpDir), "cwd 一致不应警告");
    }
}
