package dev.jclaudecode.session;

import dev.jclaudecode.TestProvider;
import dev.jclaudecode.loop.AutoCompactor;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Session 压缩点测试(FR-07b):JSONL 重写、resume 恢复、AutoCompactor.compact 端到端、session_meta。 */
class SessionTest {

    @TempDir
    Path dir;

    @Test
    void addResumeRoundtripPreservesMessagesAndIgnoresMeta() throws Exception {
        Path file = dir.resolve("s.jsonl");
        Session s = Session.open(file);
        s.add(Message.userText("你好"));
        s.add(Message.assistant(List.of(new ContentBlock.Text("回复"))));

        Session resumed = Session.resume(file);
        assertEquals(2, resumed.messages().size());
        assertEquals("你好", ((ContentBlock.Text) resumed.messages().get(0).content().get(0)).text());
        assertTrue(resumed.compactions().isEmpty());
    }
    /** R517 审查补丁:另一实例持有排它写锁(sidecar)时,append 快路径须退化全量重写且内容完整。 */
    @Test
    void concurrentLockForcesFullRewriteFallback() throws Exception {
        Path file = dir.resolve("s.jsonl");
        Path lockFile = file.resolveSibling("s.jsonl.lock");
        Session s = Session.open(file);
        s.add(Message.userText("boot")); // 先建文件,确保后续 add 能命中快路径条件
        try (var ch = java.nio.channels.FileChannel.open(lockFile,
                java.nio.file.StandardOpenOption.CREATE,
                java.nio.file.StandardOpenOption.WRITE);
             var lock = ch.lock()) {
            assertTrue(lock.isValid(), "应持有排它锁");
            // 锁期间 add:快路径 tryLock(sidecar)必失败 → 退化全量重写
            s.add(Message.userText("m1"));
        }
        List<String> duringLock = Files.readAllLines(file);
        assertEquals(2, duringLock.size(), "锁期间 m1 须完整落盘(全量重写)");
        assertEquals("boot", ((ContentBlock.Text) s.messages().get(0).content().get(0)).text());
        s.add(Message.userText("m2"));
        List<String> afterRelease = Files.readAllLines(file);
        assertEquals(3, afterRelease.size(), "锁释放后快路径恢复,二次消息正常追加");
    }

    @Test
    void compactRewritesTranscriptAndResumeRestores() throws Exception {
        Path file = dir.resolve("s.jsonl");
        Session s = Session.open(file);
        s.add(Message.userText("历史1"));
        s.add(Message.userText("历史2"));

        s.compact(List.of(Message.userText("保留的尾部")), "## Objective\n- 目标");

        // 内存状态
        assertEquals(1, s.messages().size());
        assertEquals(1, s.compactions().size());
        assertNotNull(s.systemSummary());
        assertTrue(s.systemSummary().contains("早期上下文摘要 1/1"));
        assertTrue(s.systemSummary().contains("## Objective"));

        // 文件:compaction 行在前,旧消息行被丢弃
        String content = Files.readString(file);
        assertTrue(content.contains("\"type\":\"compaction\""), "文件应含压缩点行");
        assertFalse(content.contains("历史2"), "旧消息行应被压缩替换");
        assertTrue(content.contains("保留的尾部"));

        // resume 恢复
        Session resumed = Session.resume(file);
        assertEquals(1, resumed.messages().size());
        assertEquals(1, resumed.compactions().size());
        assertNotNull(resumed.systemSummary());
    }

    @Test
    void autoCompactorEndToEndPersistsCompaction() throws Exception {
        Path file = dir.resolve("s.jsonl");
        Session s = Session.open(file);
        for (int i = 0; i < 5; i++) {
            s.add(Message.userText("历史消息内容,占一些 token 空间。" + "x".repeat(200) + i));
        }
        TestProvider provider = new TestProvider(false);

        Optional<AutoCompactor.FullCompactionResult> result = AutoCompactor.compact(s, provider, 200, 4096);

        assertTrue(result.isPresent());
        assertEquals(provider.summaryReply, result.get().summary());
        assertEquals(1, s.compactions().size());
        assertTrue(s.messages().size() < 5, "压缩后应只保留尾段");
        assertNotNull(s.systemSummary());
    }

    @Test
    void autoCompactorFailureSkipsWithoutCrashing() throws Exception {
        Path file = dir.resolve("s.jsonl");
        Session s = Session.open(file);
        for (int i = 0; i < 5; i++) {
            s.add(Message.userText("历史消息内容,占一些 token 空间。" + "x".repeat(200) + i));
        }
        TestProvider provider = new TestProvider(true); // 总结调用抛 IOException

        Optional<AutoCompactor.FullCompactionResult> result = AutoCompactor.compact(s, provider, 200, 4096);

        assertTrue(result.isEmpty(), "失败应返回 empty(跳过)");
        assertTrue(s.compactions().isEmpty(), "失败不应留下压缩点");
        assertEquals(5, s.messages().size(), "失败时会话不应被改动");
    }

    // ---- session_meta(notes/14 D3):写/恢复/压缩保留 ----

    @Test
    void writeMetaAndResumeRestoresModel() throws Exception {
        Path file = dir.resolve("s.jsonl");
        Session s = Session.open(file);
        s.add(Message.userText("你好"));
        s.writeMeta("{\"type\":\"session_meta\",\"sessionId\":\"" + s.sessionId()
                + "\",\"provider\":\"anthropic\",\"model\":\"claude-sonnet-4-6\",\"createdAt\":\"2026-09-06T00:00:00Z\"}");

        Session resumed = Session.resume(file);
        assertEquals(1, resumed.messages().size(), "meta 行不应被解析为消息");
        assertNotNull(resumed.meta());
        assertTrue(resumed.meta().contains("\"model\":\"claude-sonnet-4-6\""));
    }

    @Test
    void compactionKeepsMetaAsFirstLine() throws Exception {
        Path file = dir.resolve("s.jsonl");
        Session s = Session.open(file);
        s.writeMeta("{\"type\":\"session_meta\",\"sessionId\":\"s\",\"provider\":\"openai\",\"model\":\"gpt-4o-mini\",\"createdAt\":\"t\"}");
        s.add(Message.userText("h1"));
        s.add(Message.userText("h2"));

        s.compact(List.of(Message.userText("tail")), "sum");

        String content = Files.readString(file);
        assertTrue(content.lines().findFirst().orElse("").contains("session_meta"), "meta 应保持首行");
        Session resumed = Session.resume(file);
        assertNotNull(resumed.meta());
        assertEquals(1, resumed.messages().size());
        assertEquals(1, resumed.compactions().size());
    }

    // ---- 恢复健壮性 / 边界 ----

    @Test
    void resumeSkipsCorruptLines() throws Exception {
        Path file = dir.resolve("corrupt.jsonl");
        String nl = System.lineSeparator();
        Files.writeString(file,
                "{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":\"ok\"}]}" + nl
                        + "{not-json" + nl
                        + nl
                        + "{\"role\":\"assistant\",\"content\":[{\"type\":\"text\",\"text\":\"hi\"}]}" + nl,
                StandardCharsets.UTF_8);

        Session resumed = Session.resume(file);

        assertEquals(2, resumed.messages().size(), "坏行与空行应被跳过,只恢复合法消息");
        assertEquals("ok", ((ContentBlock.Text) resumed.messages().get(0).content().get(0)).text());
        assertEquals("hi", ((ContentBlock.Text) resumed.messages().get(1).content().get(0)).text());
    }

    @Test
    void addRejectsNullMessage() throws Exception {
        Path file = dir.resolve("null.jsonl");
        Session s = Session.open(file);
        // 缺口:add 未做空值校验 —— null 先进入内存列表,随后在 toJsonNode() 处抛 NPE,
        // 会话因此残留一条 null 消息。应在入口用 Objects.requireNonNull 前置拒绝。
        assertThrows(NullPointerException.class, () -> s.add(null));
    }

    @Test
    void transcriptDirectoryDiffersForDistinctNonAsciiDirs() throws Exception {
        Path[] created = new Path[4];
        try {
            Path a = Session.create(Path.of("D:/项目")).transcriptFile().getParent();
            Path b = Session.create(Path.of("D:/测试")).transcriptFile().getParent();
            created[0] = a;
            created[1] = b;
            // notes/380 已修复该缺陷:会话目录键 = 可读前缀 + 绝对路径 SHA-256 前 16 位。
            // 本用例原先固化的是"缺陷期行为"(断言两者相等),修复后按当时的约定翻转为 assertNotEquals。
            assertNotEquals(a, b, "不同的非 ASCII 目录必须映射到不同转写目录(notes/380 修复)");
            // 对照:ASCII 可区分的目录同样映射到不同目录
            Path c = Session.create(Path.of("D:/alpha")).transcriptFile().getParent();
            Path d = Session.create(Path.of("D:/beta")).transcriptFile().getParent();
            created[2] = c;
            created[3] = d;
            assertNotEquals(c, d, "ASCII 可区分目录应映射到不同转写目录");
        } finally {
            // 这些转写目录位于用户 home 下,测试必须自行清理,避免污染 ~/.jcc
            for (Path dir : created) {
                if (dir == null) {
                    continue;
                }
                try (var entries = Files.list(dir)) {
                    if (entries.findAny().isEmpty()) {
                        Files.deleteIfExists(dir);
                    }
                } catch (IOException e) {
                    // 清理失败不影响断言结果
                }
            }
        }
    }
}