package dev.jclaudecode.tool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 文件检查点(notes/367,阶段十 G56):
 * record/restore 逐字节一致、子目录文件、保留上限、新建文件保守保留、noop 空实现。
 */
class CheckpointsTest {

    @TempDir
    Path dir;

    @Test
    void recordThenRestoreIsByteIdentical() throws Exception {
        Path file = dir.resolve("code.txt");
        Files.writeString(file, "original-content", StandardCharsets.UTF_8);
        Checkpoints cp = new Checkpoints(dir);

        int seq = cp.record("Edit", List.of(file));
        assertTrue(seq > 0, "存在文件的快照应返回检查点序号");

        // 模拟一次修改
        Files.writeString(file, "modified-content", StandardCharsets.UTF_8);
        assertFalse(Files.readString(file).equals("original-content"));

        String result = cp.restore(seq);
        assertTrue(result.contains("已恢复"), result);
        assertEquals("original-content", Files.readString(file), "恢复后必须与快照逐字节一致");
    }

    @Test
    void restoreWorksForSubdirectoryFiles() throws Exception {
        Path sub = dir.resolve("src").resolve("main");
        Files.createDirectories(sub);
        Path file = sub.resolve("App.java");
        Files.writeString(file, "class App {}");
        Checkpoints cp = new Checkpoints(dir);

        int seq = cp.record("Edit", List.of(file));
        Files.writeString(file, "class App { void x() {} }");
        cp.restore(seq);

        assertEquals("class App {}", Files.readString(file), "子目录文件恢复后父目录必须重建");
    }

    @Test
    void restoreNonBinarySafe() throws Exception {
        // 快照是字节级拷贝:非 UTF-8 内容(如 GBK 字节)也必须原样还原
        Path file = dir.resolve("raw.dat");
        byte[] original = {(byte) 0xFF, (byte) 0xFE, 0x41, 0x00, (byte) 0x80};
        Files.write(file, original);
        Checkpoints cp = new Checkpoints(dir);

        int seq = cp.record("Edit", List.of(file));
        Files.write(file, new byte[]{0x01, 0x02});
        cp.restore(seq);

        assertEquals(original.length, Files.readAllBytes(file).length);
        assertTrue(java.util.Arrays.equals(original, Files.readAllBytes(file)), "字节级一致");
    }

    @Test
    void newFileIsNotInCheckpointAndRestoreKeepsIt() throws Exception {
        Path file = dir.resolve("new.txt");
        Checkpoints cp = new Checkpoints(dir);

        // 文件不存在(Write 新建场景):没有可快照内容,不建检查点
        int seq = cp.record("Write", List.of(file));
        assertEquals(-1, seq, "新建场景没有可回滚内容");

        Files.writeString(file, "now exists");
        // 已存在后再走一次覆盖前快照,恢复后文件应回到覆盖前状态(而不是被删除)
        int seq2 = cp.record("Write", List.of(file));
        Files.writeString(file, "overwritten");
        cp.restore(seq2);
        assertEquals("now exists", Files.readString(file));
    }

    @Test
    void pruneKeepsOnlyMostRecent() throws Exception {
        Path file = dir.resolve("f.txt");
        Files.writeString(file, "v0");
        Checkpoints cp = new Checkpoints(dir);

        final int[] first = {-1};
        for (int i = 1; i <= Checkpoints.MAX_KEEP + 3; i++) {
            int seq = cp.record("Edit", List.of(file));
            if (first[0] < 0) {
                first[0] = seq;
            }
            Files.writeString(file, "v" + i);
        }
        // 最旧的 3 个应被清掉:恢复 #first 必须报"不存在"
        assertThrows(IllegalArgumentException.class, () -> cp.restore(first[0]),
                "超出保留上限的最旧检查点应已被清理");
        // 最新的仍可恢复
        String out = cp.restore(first[0] + Checkpoints.MAX_KEEP + 2);
        assertTrue(out.contains("已恢复"));
    }

    @Test
    void listDescribesCheckpoints() throws Exception {
        Path file = dir.resolve("f.txt");
        Files.writeString(file, "data");
        Checkpoints cp = new Checkpoints(dir);
        cp.record("Edit", List.of(file));

        String listing = cp.list();
        assertTrue(listing.contains("文件检查点"));
        assertTrue(listing.contains("Edit"));
        assertTrue(listing.contains("/restore <编号>"), "清单要告诉用户怎么恢复");
    }

    @Test
    void noopImplementationDoesNothing() throws Exception {
        Checkpoints cp = Checkpoints.noop();
        Path file = dir.resolve("f.txt");
        Files.writeString(file, "x");

        assertEquals(-1, cp.record("Edit", List.of(file)));
        assertTrue(cp.list().contains("不可用"));
        assertEquals("(检查点不可用)", cp.restore(1));
        assertFalse(Files.exists(dir.resolve(".jclaudecode")), "noop 不得产生任何磁盘副作用");
    }

    @Test
    void restoreUnknownSeqFailsWithReadableError() throws Exception {
        Checkpoints cp = new Checkpoints(dir);
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> cp.restore(99));
        assertTrue(ex.getMessage().contains("不存在"));
        assertTrue(ex.getMessage().contains("/restore"), "错误信息要指向自查路径");
    }
}
