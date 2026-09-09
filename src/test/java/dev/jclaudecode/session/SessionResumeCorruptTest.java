package dev.jclaudecode.session;

import dev.jclaudecode.model.Message;
import dev.jclaudecode.model.Role;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 损坏会话恢复测试(notes/194 G-a/G-c,notes/195 断言目标,round 255):
 * resume 对坏行跳过+警告(notes/52)、好行完整恢复、未识别行保留原文不丢。
 */
class SessionResumeCorruptTest {

    private static void write(Path tf, String... lines) throws Exception {
        Files.createDirectories(tf.getParent());
        Files.writeString(tf, String.join("\n", lines) + "\n", StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
    }

    /** 断言目标 1:好/坏/未识别混合 → messages 恰 1 条,transcript 保留坏行与未识别行原文。 */
    @Test
    void resumeSkipsBadLineButKeepsGoodAndUnknownLines(@TempDir Path dir) throws Exception {
        Path tf = dir.resolve("s.jsonl");
        String goodLine = "{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":\"好消息\"}]}";
        String badLine = "not-json-at-all";
        String unknownLine = "{\"type\":\"future_block\",\"data\":1}";
        write(tf, goodLine, badLine, unknownLine);

        Session resumed = Session.resume(tf);
        List<Message> messages = resumed.messages();
        assertEquals(1, messages.size(), "坏行应跳过,好行应完整恢复(notes/195 目标 1)");
        assertEquals(Role.USER, messages.get(0).role());
        assertTrue(messages.get(0).content().get(0).toString().contains("好消息"));

        // G-c:未识别 type 行(可解析 JSON)进 transcript;坏 JSON 行被 catch 直接跳过(notes/52 语义)
        String all = String.join("\n", resumed.transcriptLines());
        assertFalse(all.contains(badLine),
                "坏 JSON 行应被跳过不进 transcript(catch 分支语义,notes/52): " + all);
        assertTrue(all.contains(unknownLine), "未识别 type 行应保留在 transcript: " + all);
        assertTrue(all.contains(goodLine), "好行原文应保留: " + all);
    }

    /** 断言目标 2:全坏文件 → 空消息会话,不抛异常(与 brokenFileYieldsEmptyWithWarning 同语义)。 */
    @Test
    void resumeAllBadLinesYieldsEmptySessionWithoutThrowing(@TempDir Path dir) throws Exception {
        Path tf = dir.resolve("s.jsonl");
        write(tf, "{broken,", "", "   ", "another-bad");

        assertDoesNotThrow(() -> {
            Session resumed = Session.resume(tf);
            assertTrue(resumed.messages().isEmpty(), "全坏文件应恢复为空消息会话(notes/195 目标 2)");
        });
    }

    /** 断言目标 3:消息级部分损坏(content 非数组)→ 消息保留但坏块丢弃。 */
    @Test
    void resumeKeepsMessageWhenContentIsNotAnArray(@TempDir Path dir) throws Exception {
        Path tf = dir.resolve("s.jsonl");
        // content 为对象而非数组:parseMessage 遍历 isArray 为 false → 空块消息保留
        write(tf, "{\"role\":\"assistant\",\"content\":{\"type\":\"text\",\"text\":\"损坏\"}}");

        Session resumed = Session.resume(tf);
        assertEquals(1, resumed.messages().size(), "content 非数组时消息应保留(notes/195 目标 3)");
        assertTrue(resumed.messages().get(0).content().isEmpty(),
                "坏块应被丢弃,消息保留空块(parseMessage 既有语义)");
    }
}
