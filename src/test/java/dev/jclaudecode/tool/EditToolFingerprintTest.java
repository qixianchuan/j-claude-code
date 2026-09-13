package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Edit 的 read-before-write 加固测试(round 497,报告 §1 #14)。
 *
 * <p><b>要守的洞</b>:原实现只比 {@code (mtime, size)}。两类外部改动能同时骗过这两者——
 * <ul>
 *   <li><b>同长度改写</b>({@code foo} → {@code bar}):size 不变;</li>
 *   <li><b>mtime 粒度粗</b>(某些文件系统秒级):同一秒内两次写入 mtime 相同。</li>
 * </ul>
 * 一旦骗过,Edit 会把外部改动<b>静默覆盖</b>(lost update)。新加的内容指纹把这类情况
 * 变成"明确拒绝"。故本类第 1 条用例<b>特意把 mtime 恢复成读数</b>,让 mtime+size 完全一致,
 * 从而证明"抓到它的是指纹而不是 mtime"。
 *
 * <p>另外钉住两件容易改坏的事:① 指纹必须能在"文件读"与"内存字节"两条路径上算出一致结果
 * (否则整个比对失效);② 写后必须刷新指纹,否则同一文件的第二次 Edit 会自杀。
 */
class EditToolFingerprintTest {

    @TempDir
    Path dir;

    private static JsonNode input(String file, String oldString, String newString) {
        var node = JsonNodeFactory.instance.objectNode();
        node.put("file_path", file);
        node.put("old_string", oldString);
        node.put("new_string", newString);
        return node;
    }

    /** 建缓存:带内容指纹(生产路径 ReadTool/WriteTool 就是这么记的)。 */
    private static FileStateCache cacheWithFingerprint(Path file) throws Exception {
        FileStateCache cache = new FileStateCache();
        cache.markRead(file, Files.getLastModifiedTime(file).toMillis(), Files.size(file),
                FileFingerprint.sha256OfFile(file));
        return cache;
    }

    /**
     * <b>本轮的招牌用例</b>:同长度改写 + mtime 被恢复 → mtime 与 size 都一致,
     * 只有内容指纹能发现。断言必须是被拒绝,而不是"安静地覆盖掉别人的改动"。
     *
     * <p><b>为什么让外部改写"保留 old_string"</b>:这样如果指纹层失效,Edit 会<b>顺利跑完</b>
     * 并把他人的改动覆盖掉(lost update)—— 那正是要防的后果。若外部改写把 old_string 改没了,
     * 没有指纹层时它会以"old_string 不存在"这种误导性理由失败,证明力反而弱了。
     */
    @Test
    void fingerprintCatchesSameLengthRewriteEvenWhenMtimeIsUnchanged() throws Exception {
        Path file = dir.resolve("f.txt");
        // "aXbY" → 外部改成 "aXcZ":同为 4 字节,old_string("X")仍在,只有尾部被别人改了
        Files.writeString(file, "aXbY", StandardCharsets.UTF_8);
        FileStateCache cache = cacheWithFingerprint(file);
        long recordedMtime = Files.getLastModifiedTime(file).toMillis();

        Files.writeString(file, "aXcZ", StandardCharsets.UTF_8);
        Files.setLastModifiedTime(file, FileTime.fromMillis(recordedMtime));
        assertEquals(4, Files.size(file));
        assertEquals(recordedMtime, Files.getLastModifiedTime(file).toMillis());

        ToolException e = assertThrows(ToolException.class,
                () -> new EditTool().invoke(new ToolContext(dir, cache),
                        input("f.txt", "X", "Z")),
                "同长度改写必须被内容指纹拦下,否则外部改动会被静默覆盖");

        assertTrue(e.getMessage().contains("内容指纹不一致"), e.getMessage());
        assertEquals("aXcZ", Files.readString(file, StandardCharsets.UTF_8),
                "拒绝时绝不能写盘,外部改动必须原样保留");
    }

    /**
     * 退化口径的边界(如实钉住,不是目标):指纹为 {@code null}(超大文件/读失败)时
     * 只能退回 mtime+size,此时同长度改写仍会漏。
     *
     * <p>把它写成用例,是为了让"将来某天把 null 改成拒绝"或"误以为 null 等于一致"这类改动
     * 必须<b>显式</b>面对这个行为,而不是悄悄漂移。
     */
    @Test
    void withoutFingerprintOnlyMtimeSizeProtects() throws Exception {
        Path file = dir.resolve("f.txt");
        Files.writeString(file, "hello world", StandardCharsets.UTF_8);
        FileStateCache cache = new FileStateCache();
        // 三参重载 = 无指纹(round 497 之前的口径)
        cache.markRead(file, Files.getLastModifiedTime(file).toMillis(), Files.size(file));
        long recordedMtime = Files.getLastModifiedTime(file).toMillis();

        Files.writeString(file, "HELLO WORLD", StandardCharsets.UTF_8);
        Files.setLastModifiedTime(file, FileTime.fromMillis(recordedMtime));

        // 无指纹时拦不住 —— 这是已知退化,不是回归
        new EditTool().invoke(new ToolContext(dir, cache), input("f.txt", "HELLO", "bye"));
        assertEquals("bye WORLD", Files.readString(file, StandardCharsets.UTF_8));
    }

    /**
     * 写后必须刷新指纹:同一文件的第二次 Edit 不能因为"记的还是旧指纹"而自杀。
     * (改这条逻辑最常见的错法是忘记把新指纹写回缓存。)
     */
    @Test
    void secondEditOnSameFileSucceedsBecauseFingerprintIsRefreshed() throws Exception {
        Path file = dir.resolve("f.txt");
        Files.writeString(file, "one two three", StandardCharsets.UTF_8);
        ToolContext ctx = new ToolContext(dir, cacheWithFingerprint(file));
        EditTool tool = new EditTool();

        tool.invoke(ctx, input("f.txt", "one", "1"));
        tool.invoke(ctx, input("f.txt", "two", "2"));

        assertEquals("1 2 three", Files.readString(file, StandardCharsets.UTF_8));
        FileStateCache.FileState state = ctx.fileState().get(file);
        assertNotNull(state.contentHash(), "写后应记录新指纹");
        assertEquals(FileFingerprint.sha256OfFile(file), state.contentHash(),
                "记录的指纹必须等于磁盘现状");
    }

    /**
     * <b>比对成立的前提</b>:{@code sha256OfFile} 与 {@code sha256OfBytes} 必须同算法同基础。
     * 两者一旦不一致,指纹校验会变成"永远不通过"(或更糟:永远通过)。
     */
    @Test
    void fileFingerprintAndByteFingerprintAgree() throws Exception {
        Path file = dir.resolve("f.txt");
        Files.writeString(file, "一致性检查 content", StandardCharsets.UTF_8);

        assertEquals(FileFingerprint.sha256OfBytes(Files.readAllBytes(file)),
                FileFingerprint.sha256OfFile(file),
                "同内容在两条路径上必须算出同一指纹");
    }

    /** 超大文件不计算指纹(返回 null = 无法校验),避免每次 Read 都为它多做一次全量读。 */
    @Test
    void oversizedFileHasNoFingerprint() throws Exception {
        Path file = dir.resolve("big.bin");
        Files.write(file, new byte[(int) FileFingerprint.MAX_HASH_BYTES + 1]);

        assertNull(FileFingerprint.sha256OfFile(file),
                "超过上限应返回 null(=无法校验),而不是算一个昂贵的哈希");

        // 边界内侧仍要有指纹(上限是"超过才退化")
        Path small = dir.resolve("small.bin");
        Files.write(small, new byte[1024]);
        assertNotNull(FileFingerprint.sha256OfFile(small));
    }

    /**
     * 把 READ 从 {@code Files.readString} 换成"自读字节 + 严格解码"后,
     * 非 UTF-8 文件仍必须给出<b>同一句可读错误</b>(而不是底层 {@code Input length = 1})。
     */
    @Test
    void nonUtf8FileStillReportedReadably() throws Exception {
        Path file = dir.resolve("gbk.txt");
        Files.write(file, new byte[]{(byte) 0xD6, (byte) 0xD0, (byte) 0xCE, (byte) 0xC4});
        FileStateCache cache = cacheWithFingerprint(file);

        ToolException e = assertThrows(ToolException.class,
                () -> new EditTool().invoke(new ToolContext(dir, cache), input("gbk.txt", "a", "b")));

        assertTrue(e.getMessage().contains("不是 UTF-8 文本"), e.getMessage());
        assertTrue(e.getMessage().contains("gbk.txt"), "错误要指出是哪个文件: " + e.getMessage());
    }
}
