package dev.jclaudecode.session;

import dev.jclaudecode.model.Message;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Session.reset() 守护测试(notes/304 D1,round 368):/clear 落地——
 * 清零后 JSONL 仍有效、meta 行保留、可继续 add 正常落盘。
 */
class SessionResetTest {

    @TempDir
    Path dir;

    @Test
    void resetClearsEverythingAndKeepsFileValid() throws Exception {
        Path transcript = dir.resolve("session.jsonl");
        Session s = Session.open(transcript);
        s.writeMeta("{\"model\":\"m1\"}");
        s.add(Message.userText("你好"));
        s.compact(List.of(Message.userText("保留")), "摘要");
        assertFalse(s.messages().isEmpty(), "前置:compact 后应留保留消息");

        s.reset();

        assertTrue(s.messages().isEmpty(), "reset 后消息应为空");
        assertTrue(s.systemSummary() == null, "reset 后压缩摘要不应残留");
        // 文件仍在且只剩 meta 行(有效 JSONL)
        assertTrue(Files.exists(transcript), "reset 不应删除转写文件");
        List<String> lines = Files.readAllLines(transcript);
        for (String line : lines) {
            // 每行仍是合法 JSON(meta 行)
            new com.fasterxml.jackson.databind.ObjectMapper().readTree(line);
        }
        assertEquals(1, lines.size(), "reset 后文件应只剩 meta 行");
        assertTrue(lines.get(0).contains("\"model\""), "meta 行应保留");
    }

    @Test
    void resetThenAddWorksNormally() throws Exception {
        Path transcript = dir.resolve("session2.jsonl");
        Session s = Session.open(transcript);
        s.add(Message.userText("第一轮"));
        s.reset();
        s.add(Message.userText("第二轮"));
        assertEquals(1, s.messages().size(), "reset 后可继续正常 add");
        List<String> lines = Files.readAllLines(transcript);
        // meta 未写过 → 文件为:新消息 1 行(reset 清掉了"第一轮",add 只落"第二轮")
        assertEquals(1, lines.size(), "reset+add 后文件应只有新消息一行");
        for (String line : lines) {
            new com.fasterxml.jackson.databind.ObjectMapper().readTree(line);
        }
        assertTrue(new String(Files.readAllBytes(transcript)).contains("第二轮"),
                "文件应只含第二轮消息");
    }
}
