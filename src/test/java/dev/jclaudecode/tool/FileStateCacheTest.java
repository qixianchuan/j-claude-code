package dev.jclaudecode.tool;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link FileStateCache} 的键归一化（R548）。
 *
 * <p><b>本类的主要价值是"记录一条经复核的否定结论"</b>：审查曾怀疑
 * "Windows 上 {@code readme.md} 与 {@code README.md} 会各查一条记录，导致 Read 后 Edit
 * 误报『请先 Read』"。实测推翻了该假设 —— 见
 * {@link #caseVariantsHitSameEntryOnCaseInsensitiveFs()}。若没有这条用例，
 * 下一个人很可能照着同一个错误假设去加 {@code toLowerCase} 折叠，
 * 而那反而会（a）让键与真实文件名脱节、（b）在区分大小写的文件系统上错误合并两个不同文件。
 */
class FileStateCacheTest {

    @TempDir
    Path dir;

    /**
     * 大小写不敏感的文件系统（Windows/macOS 默认）上，同一文件的两种写法<b>本来</b>就命中同一条记录。
     *
     * <p>机制不是 {@code normalize()}，而是 {@code WindowsPath.equals} 逐段用
     * {@code equalsIgnoreCase} 比较 —— {@code Path} 作 {@code HashMap} 键时生效。
     * 这条用例把这个事实钉住：若哪天有人改成"折叠成小写字符串"式的键（会丢真实大小写），
     * 本用例仍会绿，但 {@link #entryKeyKeepsRealCase()} 会红。
     */
    @Test
    void caseVariantsHitSameEntryOnCaseInsensitiveFs() throws Exception {
        Path mixed = dir.resolve("MiXeD.txt");
        Files.writeString(mixed, "hello", StandardCharsets.UTF_8);
        Path lower = dir.resolve("mixed.txt");
        Assumptions.assumeTrue(Files.exists(lower),
                "当前文件系统区分大小写（如 Linux ext4），本用例前提不成立，跳过");

        // 前置：两者字面不同，但 Path.equals 视为同一个 —— 这正是缓存能命中的原因
        assertNotEquals(mixed.toAbsolutePath().toString(), lower.toAbsolutePath().toString(),
                "前置：两个路径字面应不同");
        assertEquals(mixed.toAbsolutePath().normalize(), lower.toAbsolutePath().normalize(),
                "前置：大小写不敏感的系统上 Path.equals 必须折叠大小写");

        FileStateCache cache = new FileStateCache();
        cache.markRead(mixed, 1000L, 5L, "hash-1");

        assertNotNull(cache.get(mixed), "登记时用的写法应命中");
        assertNotNull(cache.get(lower), "另一种大小写写法必须命中同一条记录");
        assertEquals("hash-1", cache.get(lower).contentHash(),
                "两条写法共享同一份指纹，read-before-write 才不会假阴性");
    }

    /**
     * 缓存内部保存的是<b>真实大小写</b>的路径键（不折叠成小写串）。
     *
     * <p>判据：把同一个文件用<b>两种大小写</b>分别 markRead（后写的会覆盖前一条，
     * 因为 Path 键等价），随后用<b>原始混合大小写</b>查询必须命中 —— 并且
     * {@code toString()} 层面对大小写敏感的调用方（如把键写进日志/错误消息）不应拿到小写串。
     * 后者无法直接断言（缓存不暴露键），故由 {@link #cacheKeyIsNotLowercased()} 的源码扫描守。
     * 本用例守前半段：等价性在双向都成立。
     */
    @Test
    void entryKeyKeepsRealCase() throws Exception {
        Path mixed = dir.resolve("MiXeD.txt");
        Files.writeString(mixed, "x", StandardCharsets.UTF_8);
        Path lower = dir.resolve("mixed.txt");
        Assumptions.assumeTrue(Files.exists(lower), "文件系统区分大小写，跳过");

        FileStateCache cache = new FileStateCache();
        cache.markRead(mixed, 1L, 1L, "h-from-mixed");
        assertNotNull(cache.get(lower), "混合大小写登记的条目应能被小写写法查到");

        cache.markRead(lower, 2L, 1L, "h-from-lower");
        assertNotNull(cache.get(mixed), "小写登记的条目应能被混合大小写查到");
        assertEquals("h-from-lower", cache.get(mixed).contentHash(),
                "同一文件两种写法共用一条记录，后写覆盖前写（否则会留下两条互相矛盾的指纹）");
    }

    /** 区分大小写的文件系统上，两个不同文件必须各自独立。 */
    @Test
    void caseSensitiveFsKeepsEntriesSeparate() throws Exception {
        Path a = dir.resolve("alpha.txt");
        Files.writeString(a, "a", StandardCharsets.UTF_8);
        Path b = dir.resolve("ALPHA.txt");
        Files.writeString(b, "b", StandardCharsets.UTF_8);

        Assumptions.assumeFalse(Files.isSameFile(a, b),
                "当前文件系统不区分大小写（同名变体是同一文件），本用例前提不成立，跳过");

        FileStateCache cache = new FileStateCache();
        cache.markRead(a, 1L, 1L, "hash-a");
        cache.markRead(b, 2L, 1L, "hash-b");

        assertEquals("hash-a", cache.get(a).contentHash());
        assertEquals("hash-b", cache.get(b).contentHash());
    }

    /** {@code ..} 折叠仍然生效（键归一化的既有能力不能退化）。 */
    @Test
    void dotDotStillNormalized() throws Exception {
        Path file = dir.resolve("notes.txt");
        Files.writeString(file, "x", StandardCharsets.UTF_8);
        Path dotted = dir.resolve("sub").resolve("..").resolve("notes.txt");

        FileStateCache cache = new FileStateCache();
        cache.markRead(file, 7L, 1L, "h");

        assertNotNull(cache.get(dotted), "normalize 必须继续折叠 ..（既有行为不能退化）");
        assertEquals(7L, cache.get(dotted).mtimeMillis());
    }

    /** 未读过的文件必须返回 null（不能让归一化"张冠李戴"到别的条目）。 */
    @Test
    void unreadFileReturnsNull() throws Exception {
        Path file = dir.resolve("never-read.txt");
        Files.writeString(file, "x", StandardCharsets.UTF_8);

        FileStateCache cache = new FileStateCache();
        assertNull(cache.get(file), "未登记过的文件必须返回 null");
    }

    /**
     * 源码层守护：缓存键<b>不得</b>被改写成小写串。
     *
     * <p>为什么用源码扫描而不是行为断言：两种实现的**外部行为等价**（都能命中大小写变体），
     * 差别只在"键是否保留真实大小写"。行为测试天然测不出这个差别 —— 而这正是
     * R548 复核出结论：不该改，改了会丢真实路径。这类"行为等价、实现有别"的纪律
     * 只能靠源码扫描守（与 {@code SingleExitDisciplineTest} 同一手法）。
     */
    @Test
    void cacheKeyIsNotLowercased() throws Exception {
        Path source = Path.of("src", "main", "java", "dev", "jclaudecode", "tool", "FileStateCache.java");
        Assumptions.assumeTrue(Files.isRegularFile(source),
                "源码不在预期相对路径（IDE/非仓库根运行），跳过");
        String code = Files.readString(source, StandardCharsets.UTF_8);
        // 去掉注释再判：本类的 Javadoc 里**讨论**了 toLowerCase（那是记录结论），不算违规
        String withoutComments = code.replaceAll("(?s)/\\*.*?\\*/", "")
                .replaceAll("(?m)//.*$", "");
        assertFalse(withoutComments.toLowerCase(Locale.ROOT).contains("tolowercase"),
                "缓存键不得做 toLowerCase 折叠：WindowsPath.equals 已折叠大小写，"
                        + "再折叠会让键与真实文件名脱节，并在区分大小写的系统上错误合并两个文件");
    }
}