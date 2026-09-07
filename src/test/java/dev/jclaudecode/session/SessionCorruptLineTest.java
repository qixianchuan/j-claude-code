package dev.jclaudecode.session;

import dev.jclaudecode.model.Message;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Session 损坏行容错测试(notes/52):
 * 损坏行跳过+警告,正常行不受影响;空文件不崩。
 */
class SessionCorruptLineTest {

    @TempDir
    Path tmpDir;

    /** 正常行+损坏行混在一条文件:损坏行被跳过,正常消息仍可恢复。 */
    @Test
    void corruptLineSkippedNormalPreserved() throws IOException {
        Path f = tmpDir.resolve("test.jsonl");
        // 用合法 JSONL 格式:content 必须是数组(notes/52)
        Files.writeString(f, """
                {"type":"session_meta","provider":"test"}
                this is not valid json { broken
                {"role":"user","content":[{"type":"text","text":"你好"}]}
                {"role":"assistant","content":[{"type":"text","text":"世界"}]}
                """, StandardCharsets.UTF_8);
        Session s = Session.resume(f);
        assertEquals(2, s.messages().size(), "损坏行应被跳过,2 条正常消息保留");
        assertEquals("你好", extractText(s.messages().get(0)));
        assertEquals("世界", extractText(s.messages().get(1)));
    }

    /** 空文件→空会话,不抛 */
    @Test
    void emptyFileReturnsEmptySession() throws IOException {
        Path f = tmpDir.resolve("empty.jsonl");
        Files.writeString(f, "", StandardCharsets.UTF_8);
        Session s = Session.resume(f);
        assertTrue(s.messages().isEmpty(), "空文件应返回空会话");
    }

    /** 全部损坏行→空会话,不抛 */
    @Test
    void allCorruptReturnsEmptySession() throws IOException {
        Path f = tmpDir.resolve("bad.jsonl");
        Files.writeString(f, "not json\nalso bad\n", StandardCharsets.UTF_8);
        Session s = Session.resume(f);
        assertTrue(s.messages().isEmpty(), "全部损坏行应返回空会话");
    }

    /** 提取消息首段文本(简化断言)。 */
    private static String extractText(Message msg) {
        return msg.content().isEmpty() ? "" :
                (msg.content().get(0) instanceof dev.jclaudecode.model.ContentBlock.Text t)
                        ? t.text() : "";
    }
}
