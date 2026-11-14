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

    /** 定位某次检查点的 manifest(测试需篡改它来模拟不可信仓库)。 */
    private Path manifestOf(int seq) throws Exception {
        Path root = dir.resolve(".jclaudecode").resolve("checkpoints");
        try (var walk = Files.walk(root)) {
            return walk.filter(p -> p.getFileName().toString().equals("manifest.json"))
                    .filter(p -> {
                        try {
                            return com.fasterxml.jackson.databind.json.JsonMapper.builder().build()
                                    .readTree(Files.readString(p)).path("seq").asInt() == seq;
                        } catch (Exception e) {
                            return false;
                        }
                    })
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("未找到 #" + seq + " 的 manifest"));
        }
    }

    /** 读某次检查点的 manifest 并返回可改写的根(测试需篡改它来模拟不可信仓库)。 */
    private com.fasterxml.jackson.databind.node.ObjectNode tamperManifest(int seq) throws Exception {
        Path root = dir.resolve(".jclaudecode").resolve("checkpoints");
        var mapper = com.fasterxml.jackson.databind.json.JsonMapper.builder().build();
        try (var walk = Files.walk(root)) {
            var found = walk.filter(p -> p.getFileName().toString().equals("manifest.json"))
                    .filter(p -> {
                        try {
                            return mapper.readTree(Files.readString(p)).path("seq").asInt() == seq;
                        } catch (Exception e) {
                            return false;
                        }
                    })
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("未找到 #" + seq + " 的 manifest"));
            lastManifest = found;
        }
        return (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(
                Files.readString(lastManifest));
    }

    private Path lastManifest;

    private void writeManifest(com.fasterxml.jackson.databind.node.ObjectNode root) throws Exception {
        Files.writeString(lastManifest,
                com.fasterxml.jackson.databind.json.JsonMapper.builder().build()
                        .writerWithDefaultPrettyPrinter().writeValueAsString(root));
    }

    /**
     * R488(审查 §2.4):manifest 里的 {@code entries[].path} 上跳出 cwd 时必须被拒 ——
     * 检查点目录在仓库内,不可信仓库可以连 manifest 一起提交。
     */
    @Test
    void restoreRefusesPathOutsideCwd() throws Exception {
        Path file = dir.resolve("code.txt");
        Files.writeString(file, "v1", StandardCharsets.UTF_8);
        Checkpoints cp = new Checkpoints(dir);
        int seq = cp.record("Edit", List.of(file));

        Path escaped = dir.resolve("..").resolve("jcc-escaped-target.txt").normalize();
        Files.deleteIfExists(escaped);
        try {
            var root = tamperManifest(seq);
            var entry = (com.fasterxml.jackson.databind.node.ObjectNode) root.path("entries").get(0);
            entry.put("path", "../jcc-escaped-target.txt"); // blob 保持合法,单测路径越界这一处
            writeManifest(root);

            String result = cp.restore(seq);

            assertFalse(Files.exists(escaped), "越界 path 绝不能被写入(cwd 之外): " + escaped);
            assertTrue(result.contains("已跳过") || result.contains("越界"),
                    "必须如实报告被拒绝的条目: " + result);
        } finally {
            Files.deleteIfExists(escaped);
        }
    }

    /**
     * R488(审查 §2.4):manifest 里的 {@code entries[].blob} 是绝对路径时必须被拒 ——
     * {@code dir.resolve(绝对路径)} 会原样返回该绝对路径,等于"读任意文件并写到目标路径"。
     */
    @Test
    void restoreRefusesAbsoluteBlob() throws Exception {
        Path file = dir.resolve("code.txt");
        Files.writeString(file, "v1", StandardCharsets.UTF_8);
        Path secret = dir.getParent().resolve("jcc-secret-outside.txt");
        Files.writeString(secret, "SECRET-CONTENT", StandardCharsets.UTF_8);
        try {
            Checkpoints cp = new Checkpoints(dir);
            int seq = cp.record("Edit", List.of(file));

            var root = tamperManifest(seq);
            var entry = (com.fasterxml.jackson.databind.node.ObjectNode) root.path("entries").get(0);
            entry.put("blob", secret.toAbsolutePath().toString()); // path 保持合法,单测 blob 这一处
            writeManifest(root);

            String result = cp.restore(seq);

            assertEquals("v1", Files.readString(file),
                    "绝对 blob 不得被当作数据源覆盖目标文件(否则是任意文件读写)");
            assertTrue(result.contains("绝对路径") || result.contains("已跳过"),
                    "必须如实报告被拒绝的条目: " + result);
        } finally {
            Files.deleteIfExists(secret);
        }
    }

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

    @Test
    void seqBeyondFourDigitsIsStillVisibleToNextSeqAndList() throws Exception {
        // R542(P2-2)：“写入用 %04d、识别用 \\d{4}”是同一个事实的两张表。实测 9999 → "9999" 匹配，
        // 10000 → "10000" 不匹配 → 5 位目录对 nextSeq/prune/list 全部不可见，于是之后每次 record
        // 都算出同一个 seq 并写进**同一个**目录（manifest 与 blob 互相覆盖）且永不回收。
        Path root = dir.resolve(".jclaudecode").resolve("checkpoints");
        Files.createDirectories(root.resolve("9999"));
        Files.createDirectories(root.resolve("10000"));   // 模拟已经长到 5 位的历史目录
        Path file = dir.resolve("a.txt");
        Files.writeString(file, "content", java.nio.charset.StandardCharsets.UTF_8);

        Checkpoints cp = new Checkpoints(dir);
        int seq = cp.record("Edit", List.of(file));
        assertTrue(seq >= 10001, "5 位目录必须被 nextSeq 看到，实际 seq=" + seq);
        try (var walk = Files.walk(root)) {
            assertTrue(walk.anyMatch(p -> p.getFileName().toString().equals(Checkpoints.dirName(seq))),
                    "新检查点目录名必须能被写入（dirName 与实际目录一致）");
        }
        assertTrue(cp.list().contains(Integer.toString(seq)), "新检查点必须出现在 list() 里");
    }

    @Test
    void restoreLeavesNoOrphanTempFile() throws Exception {
        // R542(P2-7)：/restore 旧实现是原地截断式 copy，与本仓给 Write/Edit 立的“不得留半截”纪律相悖；
        // 现走原子替换，断言恢复后目标目录里没任何临时文件残留。
        Path file = dir.resolve("b.txt");
        Files.writeString(file, "v1", java.nio.charset.StandardCharsets.UTF_8);
        Checkpoints cp = new Checkpoints(dir);
        int seq = cp.record("Edit", List.of(file));
        Files.writeString(file, "v2-tampered", java.nio.charset.StandardCharsets.UTF_8);
        cp.restore(seq);
        assertEquals("v1", Files.readString(file), "恢复应回到快照内容");
        try (var walk = Files.walk(dir)) {
            assertTrue(walk.noneMatch(p -> p.getFileName().toString().endsWith(".tmp")),
                    "不得在用户项目目录留下孤儿临时文件");
        }
    }

    /**
     * 挂账 6.8 ①:单 blob 超限的文件不进检查点。
     *
     * <p>修复前 {@code record} 会把任意大小的文件逐字节 copy 进 blob,返回有效序号;
     * 一个 50 文件 × 10MB 的批次 × 20 个检查点就是 10GB 落在项目内 .jclaudecode。
     * 这里注入 64 字节的单 blob 上限,在 KB 级数据上验证"超限即跳过、不建检查点"。
     */
    @Test
    void oversizedBlobIsNotSnapshotted() throws Exception {
        Checkpoints cp = new Checkpoints(dir, 64, 1_000_000);
        Path file = dir.resolve("big.txt");
        Files.write(file, new byte[128]);

        int seq = cp.record("Edit", List.of(file));

        assertEquals(-1, seq,
                "唯一可快照文件超过单 blob 上限 → 没有可回滚内容,不应建检查点(修复前会 copy 出大 blob)");
    }

    /**
     * 挂账 6.8 ②:检查点总体积超限时,必须按字节裁掉最旧的,而不是只按个数。
     *
     * <p>修复前 {@code prune()} 只按 {@link Checkpoints#MAX_KEEP} 个数裁剪;这里注入
     * 300 字节的总体积上限、连建 8 个小检查点(个数远未到 20),断言最旧的已被裁掉。
     */
    @Test
    void pruneByTotalBytesRemovesOldestCheckpoints() throws Exception {
        Checkpoints cp = new Checkpoints(dir, 1024, 300);
        Path file = dir.resolve("f.txt");
        Files.write(file, new byte[100]);

        int first = -1;
        for (int i = 1; i <= 8; i++) {
            int seq = cp.record("Edit", List.of(file));
            if (first < 0) {
                first = seq;
            }
        }

        final int oldest = first;
        assertThrows(IllegalArgumentException.class, () -> cp.restore(oldest),
                "总体积超过上限时最旧检查点应被按字节裁掉(修复前 8 < MAX_KEEP=20,一个都不会裁)");
    }
}
