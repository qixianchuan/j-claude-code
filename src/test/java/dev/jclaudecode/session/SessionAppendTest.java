package dev.jclaudecode.session;

import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R515:落盘增量追加(快路径)与全量重写的分账。
 *
 * <p>快路径 = 磁盘与内存"只差最后一条消息行"且 meta 未变 → O(1) 单行 APPEND;
 * 结构性变更(compact/rewind/reset)显式置账本未知,强制全量重写。
 * 此前每条消息全量重写是 O(n²) 写放大(10MB 转写每条消息重写 10MB),长会话不可持续。
 */
class SessionAppendTest {

    private static final String META = "{\"type\":\"session_meta\",\"id\":\"t\",\"cwd\":\"C:/x\"}";

    @Test
    void addUsesAppendFastPathAndFileStaysConsistent(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("s.jsonl");
        Session s = Session.open(file);
        s.writeMeta(META);
        s.add(Message.userText("一"));
        s.add(Message.assistant(List.of(new ContentBlock.Text("二"))));
        s.add(Message.userText("三"));

        // 账本:首条全量重写建文件,后两条追加 → 3 行
        assertEquals(3, s.flushedTranscriptLinesForTest(), "三次 add 后账本应为 3 行");
        List<String> lines = Files.readAllLines(file);
        assertEquals(4, lines.size(), "meta + 3 条消息");
        assertEquals(META, lines.get(0), "meta 行恒在首行");

        // 内容与全量重写语义等价:resume 读回全部
        Session back = Session.resume(file);
        assertEquals(3, back.messages().size());
        assertEquals(META, back.meta());
        assertEquals(3, back.flushedTranscriptLinesForTest(), "resume 账本按磁盘初始化");
    }

    @Test
    void resumeThenAddContinuesAppendingWithoutFullRewrite(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("s.jsonl");
        Files.writeString(file, META + "\n"
                + "{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":\"一\"}]}\n"
                + "{\"role\":\"assistant\",\"content\":[{\"type\":\"text\",\"text\":\"二\"}]}\n");

        Session s = Session.resume(file);
        assertEquals(2, s.messages().size());
        s.add(Message.userText("三"));

        assertEquals(3, s.flushedTranscriptLinesForTest(), "resume 后账本按磁盘初始化,add 走追加");
        List<String> lines = Files.readAllLines(file);
        assertEquals(4, lines.size(), "追加语义:文件只多一行,历史行原样保留");
        assertTrue(lines.get(3).contains("三"), "新增行在尾部");
        assertEquals(3, Session.resume(file).messages().size());
    }

    @Test
    void resetFallsBackToFullRewriteThenAppendResumes(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("s.jsonl");
        Session s = Session.open(file);
        s.writeMeta(META);
        s.add(Message.userText("一"));
        s.add(Message.userText("二"));

        s.reset(); // 结构性变更 → 全量重写(文件只剩 meta 行)
        assertEquals(1, Files.readAllLines(file).size(), "reset 后文件只剩 meta 行");
        assertEquals(0, s.flushedTranscriptLinesForTest());

        s.add(Message.userText("新的一条")); // 账本 0 == size-1 → 追加恢复
        assertEquals(1, s.flushedTranscriptLinesForTest());
        List<String> lines = Files.readAllLines(file);
        assertEquals(2, lines.size(), "meta + 新消息");
        assertEquals(1, Session.resume(file).messages().size());
    }

    /**
     * R515 关键回归:compact 是 clear 后整体重建,行数可能恰好等于"旧账本+1"
     * (5 行会话压成 1 标记 + 5 保留)—— 纯计数判断会让 append 误触发,
     * 只追加末行、压缩标记与保留历史全部静默丢失。显式账本失效后必须走全量重写。
     */
    @Test
    void compactWithCoincidentalLineCountStillRewritesFully(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("s.jsonl");
        Session s = Session.open(file);
        s.writeMeta(META);
        s.add(Message.userText("一"));
        s.add(Message.userText("二"));
        s.add(Message.userText("三"));
        s.add(Message.userText("四"));
        s.add(Message.userText("五"));
        assertEquals(5, s.flushedTranscriptLinesForTest());

        // 保留全部 5 条消息 + 1 条压缩标记 = 6 行 = 旧账本 + 1(巧合行数)
        // 注意传拷贝:messages() 是不可修改视图,直接回传会在 compact 内部 clear 时被清空
        s.compact(new java.util.ArrayList<>(s.messages()), "压缩摘要");

        List<String> lines = Files.readAllLines(file);
        assertEquals(7, lines.size(), "meta + 压缩标记 + 5 条保留消息(全量重写后)");
        assertTrue(lines.stream().anyMatch(l -> l.contains("\"type\":\"compaction\"")),
                "压缩标记必须落盘(误走 append 会静默丢失): " + lines);
        assertTrue(lines.stream().filter(l -> l.contains("\"role\":\"user\"")).count() == 5,
                "5 条保留消息必须完整落盘");
        // 压缩后账本刷新为 6,后续 add 恢复追加(6+1=7)
        s.add(Message.userText("六"));
        assertEquals(7, s.flushedTranscriptLinesForTest());
        assertEquals(6, Session.resume(file).messages().size());
    }
}
