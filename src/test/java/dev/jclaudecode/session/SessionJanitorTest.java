package dev.jclaudecode.session;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 会话目录垃圾清理测试(round 493)。
 *
 * <p><b>本类的重心是"不该删的别删"</b>,不是"能删多少"。清理一旦判错就是不可逆的数据损失,
 * 故每条"保留"判据都单独立用例:软删回收站、会话文件、子目录、不认识的条目、刚动过的目录。
 *
 * <p><b>写测试时踩到的坑(记下来免得下次再踩)</b>:往目录里写文件会刷新<b>目录自身</b>的 mtime,
 * 把"2 小时前"变成"刚刚",于是目录被新鲜度保护挡下、断言因"根本没扫到它"而失败。
 * 故夹具顺序必须是"<b>先写内容、后改时间</b>";并且每条用例都先断言 {@code scanned()},
 * 否则"目录被跳过"会让"zombieCount 为 0"这类断言<b>真空通过</b>。
 */
class SessionJanitorTest {

    /**
     * 造一个"2 小时前动过"的目录(避开新鲜度保护),内容由 {@code populate} 写入。
     *
     * <p>顺序刻意是"先写内容、后改时间":写文件会刷新目录 mtime。
     */
    private static Path agedDir(Path root, String name, Consumer<Path> populate) throws IOException {
        Path dir = Files.createDirectory(root.resolve(name));
        if (populate != null) {
            populate.accept(dir);
        }
        Files.setLastModifiedTime(dir, FileTime.fromMillis(
                System.currentTimeMillis() - Duration.ofHours(2).toMillis()));
        return dir;
    }

    private static SessionJanitor.Scan scanNow(Path root) {
        return SessionJanitor.scan(root, SessionJanitor.DEFAULT_FRESHNESS, System.currentTimeMillis());
    }

    private static void write(Path dir, String fileName, String content) {
        try {
            Files.writeString(dir.resolve(fileName), content);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 完全空的目录是最典型的垃圾:开了没写就退出。 */
    @Test
    void emptyDirIsZombie(@TempDir Path root) throws Exception {
        agedDir(root, "proj-empty", null);

        var scan = scanNow(root);

        assertEquals(1, scan.scanned(), "目录必须真的被扫到(否则下面的断言是真空通过)");
        assertEquals(1, scan.zombieCount());
        assertEquals(0, scan.kept());
    }

    /** 只含 {@code <id>.jsonl.tmp} 崩溃残留的目录同样是垃圾(就是 R454 那类残留)。 */
    @Test
    void dirWithOnlyCrashResidueIsZombie(@TempDir Path root) throws Exception {
        agedDir(root, "proj-tmp", dir -> write(dir, "abc.jsonl.tmp", "half-written"));

        var scan = scanNow(root);

        assertEquals(1, scan.scanned());
        assertEquals(1, scan.zombieCount(), "只剩流式写盘被杀留下的 .tmp,应可清理");
    }

    /** 有会话转写 → 保留。 */
    @Test
    void dirWithSessionIsKept(@TempDir Path root) throws Exception {
        agedDir(root, "proj-live", dir -> write(dir, "abc.jsonl", "{}\n"));

        var scan = scanNow(root);

        assertEquals(1, scan.scanned());
        assertEquals(0, scan.zombieCount());
        assertEquals(1, scan.kept());
    }

    /**
     * <b>软删的会话是用户的回收站,绝不能当垃圾清掉</b>
     * ({@code /sessions rm} 把它改名成 {@code <id>.jsonl.deleted-<时间戳>} 留给用户恢复)。
     */
    @Test
    void softDeletedSessionIsNeverPurged(@TempDir Path root) throws Exception {
        agedDir(root, "proj-recycled", dir -> write(dir, "abc.jsonl.deleted-1757000000000", "{}\n"));

        var scan = scanNow(root);

        assertEquals(1, scan.scanned());
        assertEquals(0, scan.zombieCount(), "软删回收站必须保留(Trash-not-delete 纪律)");
        assertEquals(1, scan.kept());
    }

    /** 不认识的条目一律保留:宁可漏清,不可误删。 */
    @Test
    void unknownEntryMakesDirKept(@TempDir Path root) throws Exception {
        agedDir(root, "proj-unknown", dir -> write(dir, "notes.txt", "手写的备忘"));

        var scan = scanNow(root);

        assertEquals(1, scan.scanned());
        assertEquals(0, scan.zombieCount(), "认不出来的条目一律不动");
        assertEquals(1, scan.kept());
    }

    /** 有子目录 → 保留(本类不递归,也不替用户判断子目录里是什么)。 */
    @Test
    void subdirectoryMakesDirKept(@TempDir Path root) throws Exception {
        agedDir(root, "proj-nested", dir -> {
            try {
                Files.createDirectory(dir.resolve("tasks"));
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        });

        var scan = scanNow(root);

        assertEquals(1, scan.scanned());
        assertEquals(0, scan.zombieCount(), "有子目录就不能当空壳删");
        assertEquals(1, scan.kept());
    }

    /** 根下的散文件不归本类管:不计入、更不会被删。 */
    @Test
    void strayFileAtRootIsIgnored(@TempDir Path root) throws Exception {
        Files.writeString(root.resolve("stray.txt"), "不在项目目录里");

        var scan = scanNow(root);

        assertEquals(0, scan.scanned());
        assertEquals(0, scan.zombieCount());
    }

    /**
     * 新鲜度保护:"已 open 但还没写第一条转写"的活会话与本类要清的目标完全同形,
     * 只有时间能区分 —— 故窗口内的目录一律跳过。
     */
    @Test
    void freshDirIsProtectedThenBecomesZombieAfterWindow(@TempDir Path root) throws Exception {
        Path dir = Files.createDirectory(root.resolve("proj-fresh"));
        long now = System.currentTimeMillis();

        // 5 分钟前动过 → 保护(DEFAULT 是 10 分钟)
        Files.setLastModifiedTime(dir, FileTime.fromMillis(now - Duration.ofMinutes(5).toMillis()));
        var stillProtected = SessionJanitor.scan(root, SessionJanitor.DEFAULT_FRESHNESS, now);
        assertEquals(1, stillProtected.scanned());
        assertEquals(0, stillProtected.zombieCount(), "窗口内不得判为垃圾");
        assertEquals(1, stillProtected.tooFresh());

        // 超过窗口 → 不再保护
        Files.setLastModifiedTime(dir, FileTime.fromMillis(
                now - SessionJanitor.DEFAULT_FRESHNESS.toMillis() - 1_000));
        var expired = SessionJanitor.scan(root, SessionJanitor.DEFAULT_FRESHNESS, now);
        assertEquals(1, expired.zombieCount(), "超过窗口应可清理");
        assertEquals(0, expired.tooFresh());
    }

    /** 根不存在时如实返回全零,不抛异常(首次使用、数据根还没建)。 */
    @Test
    void missingRootYieldsEmptyScan(@TempDir Path root) {
        var scan = SessionJanitor.scan(root.resolve("nope"), SessionJanitor.DEFAULT_FRESHNESS,
                System.currentTimeMillis());

        assertEquals(0, scan.scanned());
        assertEquals(0, scan.zombieCount());
    }

    /** 正常清理:删掉垃圾、保留有用目录,且再扫一次归零(幂等)。 */
    @Test
    void purgeRemovesZombiesAndKeepsTheRest(@TempDir Path root) throws Exception {
        agedDir(root, "proj-empty", null);
        Path live = agedDir(root, "proj-live", dir -> write(dir, "keep.jsonl", "{}\n"));

        var scan = scanNow(root);
        assertEquals(2, scan.scanned());
        assertEquals(1, scan.zombieCount());

        var purge = SessionJanitor.purge(scan.zombies());

        assertEquals(1, purge.deleted());
        assertTrue(purge.failures().isEmpty(), "正常路径不应有失败: " + purge.failures());
        assertTrue(Files.exists(live.resolve("keep.jsonl")), "有用的会话必须纹丝不动");
        assertEquals(0, scanNow(root).zombieCount(), "清理后应归零(幂等)");
    }

    /**
     * <b>扫描到删除之间的窗口必须由删除方兜住</b>:列表可能是几秒前扫出来的,
     * 期间某个目录刚被写进一条真实会话 —— 此时必须放弃删除,而不是照单删掉。
     */
    @Test
    void purgeSkipsDirThatGainedContentAfterScan(@TempDir Path root) throws Exception {
        Path dir = agedDir(root, "proj-racing", null);
        var scan = scanNow(root);
        assertEquals(1, scan.zombieCount());

        // 扫描之后、删除之前:真实会话落盘(用户此刻正在这个目录里工作)
        write(dir, "live.jsonl", "{}\n");

        var purge = SessionJanitor.purge(scan.zombies());

        assertEquals(0, purge.deleted(), "扫描后新增了真实会话,必须放弃删除");
        assertEquals(1, purge.failures().size(), "放弃的目录要记为失败,便于下次重试");
        assertTrue(Files.exists(dir.resolve("live.jsonl")), "真实会话绝不能因扫描过期而被删");
    }
}
