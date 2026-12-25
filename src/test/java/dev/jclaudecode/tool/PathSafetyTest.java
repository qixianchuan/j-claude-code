package dev.jclaudecode.tool;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** PathSafety 越界判定测试(FR-22 / notes/13 D6)。 */
class PathSafetyTest {

    @TempDir
    Path dir;

    /**
     * cwd 内指向 cwd 外的符号链接必须被拒绝:词法 normalize 不解析链接,
     * 单纯 startsWith 会被 {@code link -> ../x} 绕过(审查 round 28 修复)。
     * 无符号链接权限的环境(未开开发者模式的 Windows)直接跳过。
     */
    @Test
    void symlinkInsideCwdIsRejected() throws Exception {
        Path target = dir.getParent().resolve("symlink-target-" + System.nanoTime() + ".txt");
        Path link = dir.resolve("link.txt");
        try {
            Files.writeString(target, "outside");
            try {
                Files.createSymbolicLink(link, target);
            } catch (UnsupportedOperationException | FileSystemException e) {
                Assumptions.abort("当前环境不支持创建符号链接,跳过: " + e);
            }
            // 环境自检:链接必须真的可用(Windows 未开开发者模式时 createSymbolicLink 会
            // 返回成功但链接不可用),否则本用例在此环境没有意义 → 跳过而非失败
            if (!Files.isSymbolicLink(link)) {
                Assumptions.abort("符号链接创建后不可用(无权限/未开开发者模式),跳过");
            }
            Path resolved = link.toRealPath();
            Assumptions.assumeFalse(resolved.startsWith(dir.toRealPath()), "链接未指向 cwd 外,跳过");

            assertFalse(PathSafety.isInside(dir, link), "指向 cwd 外的符号链接不应视为 cwd 内");
            assertThrows(ToolException.class, () -> PathSafety.resolveInside(dir, "link.txt"));
        } finally {
            Files.deleteIfExists(link);
            Files.deleteIfExists(target);
        }
    }

    /** 空/空白路径 → ToolException,而不是把 cwd 自身当目标写入。 */
    @Test
    void resolveRejectsBlankPath() {
        assertThrows(ToolException.class, () -> PathSafety.resolve(dir, null));
        assertThrows(ToolException.class, () -> PathSafety.resolve(dir, ""));
        assertThrows(ToolException.class, () -> PathSafety.resolve(dir, "   "));
    }

    @Test
    void parentTraversalIsRejected() {
        assertThrows(ToolException.class, () -> PathSafety.resolveInside(dir, "../outside.txt"));
    }

    /**
     * 同前缀的兄弟目录不算 cwd 内。
     * {@code Path#startsWith} 按路径分段比较,{@code /x/proj2} 不以 {@code /x/proj} 开头,
     * 这里守住"字符串前缀比较"这种错误实现。
     */
    @Test
    void siblingDirectoryWithSamePrefixIsRejected() throws Exception {
        Path cwd = dir.resolve("proj");
        Path sibling = dir.resolve("proj2");
        Files.createDirectories(cwd);
        Files.createDirectories(sibling);

        assertFalse(PathSafety.isInside(cwd, sibling), "proj2 不应被视为 proj 内");
        assertFalse(PathSafety.isInside(cwd, sibling.resolve("a.txt")));
        assertTrue(PathSafety.isInside(cwd, cwd.resolve("a.txt")), "cwd 内路径应放行");
    }

    /**
     * 挂账 5(notes/428):cwd 自身经链接进入时,指向真实位置的绝对路径仍须判为"内"。
     *
     * <p>旧实现"词法前缀不匹配 → 立即返回 false":cwd 是链接时(以 junction / symlink
     * 路径打开项目),真实路径词法上不在 root 下,被当作越界 —— ReadTool 误弹确认、
     * 拒写。修复后词法前缀不再是判据,统一由真实路径比较定论(见 {@link PathSafety#isInside})。
     *
     * <p>链接创建失败 = 平台适配缺陷,<b>fail 而非 skip</b>(junction 免特权;
     * 静默跳过会让本回归消失,参见本类符号链接用例的教训)。
     */
    @Test
    void realPathUnderLinkedCwdIsInside() throws Exception {
        Path realProj = Files.createDirectories(dir.resolve("realproj"));
        Files.writeString(realProj.resolve("a.txt"), "x");
        Path outside = Files.createDirectories(dir.resolve("other"));
        Files.writeString(outside.resolve("b.txt"), "y");
        Path linkCwd = dirLinkTo(dir.resolve("linkproj"), realProj);

        try {
            assertTrue(Files.exists(linkCwd.resolve("a.txt")), "链接自检:应能经链接访问目标内容");
            assertTrue(PathSafety.isInside(linkCwd, realProj.resolve("a.txt")),
                    "cwd 经链接进入时,真实位置的文件应判为 cwd 内(修复前被词法快速判否误拒)");
            assertTrue(PathSafety.isInside(linkCwd, linkCwd.resolve("a.txt")),
                    "经链接形态的路径也应判为 cwd 内");
            assertTrue(PathSafety.isInside(linkCwd, realProj.resolve("new.txt")),
                    "新建文件(父目录真实存在于 cwd 内)应判为内,否则 Write 被误拒");
            assertFalse(PathSafety.isInside(linkCwd, outside.resolve("b.txt")),
                    "真实根之外仍须拒绝 —— 词法上同在父目录下不能当通行证");
        } finally {
            Files.deleteIfExists(linkCwd);
        }
    }

    /**
     * 反方向:cwd 内一个指向 cwd 外的目录链接,其内容必须判为越界(审查 P1-6)。
     *
     * <p><b>为什么要单独一条</b>:{@link #symlinkInsideCwdIsRejected} 才是"逃逸方向"的
     * 标准用例,但它依赖 {@code Files.createSymbolicLink} —— 未开开发者模式的 Windows
     * 上建出来是不可用的链接,该用例只能 abort。本用例改用 {@link #dirLinkTo}
     * (Windows 走 {@code mklink /J} junction,免特权),于是"链接逃逸必须拒绝"这条
     * 安全性质在 Windows 上也有真实覆盖,而不是只剩 {@link #realPathUnderLinkedCwdIsInside}
     * 那个放行方向。
     *
     * <p>被测判定是 {@link PathSafety#isInside}:它只看<b>真实路径</b>,而 junction /
     * symlink 在 {@code toRealPath} 下都会解开到区外目标 —— 所以这里钉住的是
     * "链接形态不能成为越界通行证"。
     *
     * <p>链接创建失败 = 平台适配缺陷,<b>fail 而非 skip</b>(与同类用例一致:
     * 静默跳过会让本回归在目标平台上直接消失)。
     */
    @Test
    void dirLinkEscapeIsRejected() throws Exception {
        Path cwd = Files.createDirectories(dir.resolve("esc-proj"));
        Path outside = Files.createDirectories(dir.resolve("esc-outside"));
        Files.writeString(outside.resolve("secret.txt"), "outside-only");
        Path escape = dirLinkTo(cwd.resolve("escape"), outside);

        try {
            // 自检:链接必须真的能穿透到区外内容,否则后面的"拒绝"是空断言
            assertTrue(Files.exists(escape.resolve("secret.txt")),
                    "链接自检:应能经链接访问 cwd 外的目标内容");
            assertFalse(PathSafety.isInside(cwd, escape),
                    "cwd 内指向 cwd 外的目录链接不应视为 cwd 内");
            assertFalse(PathSafety.isInside(cwd, escape.resolve("secret.txt")),
                    "经越界链接访问到的文件同样不应视为 cwd 内");
            assertThrows(ToolException.class, () -> PathSafety.resolveInside(cwd, "escape"),
                    "严格策略必须拒绝越界链接本身");
            // 指向区外不可写路径的新建文件同样要堵:父目录是越界链接
            assertThrows(ToolException.class, () -> PathSafety.resolveInside(cwd, "escape/new.txt"),
                    "经越界链接新建文件必须被拒绝,否则 Write 可在区外落盘");
        } finally {
            Files.deleteIfExists(escape);
        }
    }

    /** 建目录链接:Windows 走 junction(免特权),其它平台走符号链接;失败即 fail。 */
    private static Path dirLinkTo(Path link, Path target) throws Exception {
        boolean windows = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win");
        if (windows) {
            Process p = new ProcessBuilder("cmd", "/c", "mklink", "/J",
                    link.toAbsolutePath().toString(), target.toAbsolutePath().toString())
                    .redirectErrorStream(true).start();
            assertEquals(0, p.waitFor(),
                    "mklink /J 创建 junction 失败 —— 平台适配缺陷应修测试,不得静默跳过");
        } else {
            Files.createSymbolicLink(link, target.toAbsolutePath());
        }
        return link;
    }

    /**
     * 原子写的临时文件名必须每次不同(R523,审查挂账)。
     *
     * <p>固定 {@code <目标>.tmp} 时,两个进程并发编辑同一文件会共用同一条 tmp 路径:
     * 后写者覆盖前者的内容,或前者的 move 把后者的 tmp 移走让后者撞 NoSuchFile。
     * 这里钉住"两次调用给出不同路径"这一可确定性验证的不变量 —— 真正的跨进程竞态
     * 无法在单测里稳定复现(时序相关),但不变量本身可以。
     */
    @Test
    void uniqueTempSiblingDiffersPerCall() {
        Path target = dir.resolve("pom.xml");
        Path a = PathSafety.uniqueTempSibling(target);
        Path b = PathSafety.uniqueTempSibling(target);

        assertFalse(a.equals(b), "同一目标的两次调用必须给出不同临时路径");
        assertFalse(a.toString().contentEquals(b.toString()));
        // nanoTime 单调:连打两次也不该撞(同一进程内不会重现)
        assertEquals(2L, java.util.stream.Stream.of(a, b).distinct().count(),
                "两次调用应给出两个不同路径");
    }

    /**
     * 临时文件必须与目标同目录:ATOMIC_MOVE 跨卷会退化成"复制 + 删",失去原子性。
     * 同时保留目标名作前缀(残留文件可追溯到是哪个目标),并以 .tmp 结尾(与既有约定一致)。
     */
    @Test
    void uniqueTempSiblingStaysInSameDirectory() {
        Path target = dir.resolve("src").resolve("Main.java");
        Path tmp = PathSafety.uniqueTempSibling(target);

        assertEquals(target.getParent(), tmp.getParent(),
                "临时文件必须与目标同目录,否则 ATOMIC_MOVE 跨卷会失去原子性");
        assertTrue(tmp.getFileName().toString().startsWith("Main.java."),
                "临时名应保留目标文件名作前缀,便于残留时追溯");
        assertTrue(tmp.getFileName().toString().endsWith(".tmp"), "临时名应以 .tmp 结尾");
        assertFalse(Files.exists(tmp), "本方法只算路径,不应创建文件(写入由调用方负责)");
    }

    /**
     * R548(P1):原子替换必须保留目标文件属性。
     *
     * <p><b>守的是什么</b>:实现是"新建临时文件 → 原子 move 覆盖",新文件是全新文件记录,
     * 属性不会自动带过去。此前 {@code Edit} 一次就会把 {@code chmod 755} 的脚本变回
     * umask 默认值、把 {@code 0600} 的私密文件放宽、在 Windows 上丢掉隐藏属性 ——
     * 全程静默(工具结果只报"已替换 N 处")。
     *
     * <p>Windows 上钉 hidden/readOnly(用 DOS 视图);POSIX 上钉权限位。当前平台不支持的
     * 一项跳过 —— 这与本类既有 {@code symlinkInsideCwdIsRejected} 的平台门控同口径。
     */
    @Test
    void atomicReplacePreservesFileAttributes() throws Exception {
        Path target = dir.resolve("script.sh");
        Files.writeString(target, "old");

        boolean windows = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win");
        if (windows) {
            java.nio.file.attribute.DosFileAttributeView dos = Files.getFileAttributeView(
                    target, java.nio.file.attribute.DosFileAttributeView.class);
            Assumptions.assumeTrue(dos != null, "本环境无 DOS 属性视图,跳过");
            dos.setHidden(true);
            assertTrue(dos.readAttributes().isHidden(), "前置:隐藏属性应已设置");

            PathSafety.atomicReplace(target, "new");

            assertTrue(dos.readAttributes().isHidden(),
                    "原子替换后隐藏属性必须保留(否则每次 Edit 都把用户设的属性抹掉)");
            assertEquals("new", Files.readString(target), "内容仍须正确替换");
        } else {
            java.util.Set<java.nio.file.attribute.PosixFilePermission> perms =
                    java.util.EnumSet.of(
                            java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                            java.nio.file.attribute.PosixFilePermission.OWNER_WRITE,
                            java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE,
                            java.nio.file.attribute.PosixFilePermission.GROUP_READ,
                            java.nio.file.attribute.PosixFilePermission.OTHERS_READ);
            try {
                Files.setPosixFilePermissions(target, perms);
            } catch (UnsupportedOperationException e) {
                Assumptions.abort("本环境无 POSIX 权限视图,跳过");
            }
            assertEquals(perms, Files.getPosixFilePermissions(target), "前置:权限位应已设置");

            PathSafety.atomicReplace(target, "new");

            assertEquals(perms, Files.getPosixFilePermissions(target),
                    "原子替换后权限位必须保留(否则一次 Edit 就把 0755 变回 0644)");
            assertEquals("new", Files.readString(target), "内容仍须正确替换");
        }
    }

    /**
     * R548(P1):覆盖只读目标时,错误信息必须可操作。
     *
     * <p>此前抛的是 {@code AccessDeniedException},消息形如
     * {@code ...script.sh.4156-392943520412300.tmp -> ...script.sh} —— 用户看到"临时文件
     * 移不过去",模型以为是工具坏了而反复重试。现在翻译成"目标文件是只读的,请先清除
     * 只读属性"这类能指导下一步的话。
     *
     * <p>刻意<b>不</b>自动清只读位:只读是用户设的保护,静默绕过比报错更糟 —— 这一点
     * 也一并钉住(断言文件内容未被改写)。
     */
    @Test
    void atomicReplaceOnReadOnlyTargetGivesActionableError() throws Exception {
        Path target = dir.resolve("ro.txt");
        Files.writeString(target, "original");

        java.nio.file.attribute.DosFileAttributeView dos = Files.getFileAttributeView(
                target, java.nio.file.attribute.DosFileAttributeView.class);
        Assumptions.assumeTrue(dos != null, "本环境无 DOS 属性视图(非 Windows),跳过");
        dos.setReadOnly(true);

        java.io.IOException e = assertThrows(java.io.IOException.class,
                () -> PathSafety.atomicReplace(target, "should-not-happen"),
                "只读目标应给出可读错误,而不是静默成功");

        String msg = e.getMessage() == null ? "" : e.getMessage();
        assertTrue(msg.contains("只读") || msg.contains("占用"),
                "错误信息应点明成因(只读/占用),实际: " + msg);
        assertTrue(msg.contains("只读") || msg.contains("清除"),
                "错误信息应给出可操作的下一步,实际: " + msg);
        assertTrue(msg.contains("目标文件是只读的"),
                "已确认是只读目标时应给出针对性提示,实际: " + msg);
        assertFalse(msg.contains(".tmp"),
                "错误信息不应把内部临时文件名暴露给用户,实际: " + msg);
        try (var leftovers = Files.list(dir)) {
            assertTrue(leftovers.noneMatch(p -> p.getFileName().toString().endsWith(".tmp")),
                    "覆盖失败后临时文件必须被清理,不能留下孤儿 .tmp");
        }

        // 只读保护不得被绕过:内容必须还是原样
        assertEquals("original", Files.readString(target),
                "只读目标未被授权修改,内容不得变化");

        dos.setReadOnly(false);
    }

    /**
     * 挂账 6.3：用户项目目录里"匹配本仓命名模式"的陈旧 {@code .tmp} 崩溃残留必须被清掉。
     *
     * <p><b>要证明什么</b>：{@link PathSafety#uniqueTempSibling} 把临时文件放在目标同目录
     * （ATOMIC_MOVE 不跨卷所必需），{@code Session.cleanupStaleTmpFiles} 只清会话目录、
     * {@code SessionJanitor} 只清 {@code projects/} —— 项目目录里的残留无人清理，会被
     * Glob/Grep 当普通文件扫出来喂给模型，也让 {@code git status} 变脏。这里模拟"上次进程
     * 在 write 与 move 之间被杀"留下的残留，断言一次成功的原子写会顺手把它清掉。
     *
     * <p>同时钉住反方向：命名不匹配本仓模式的用户文件（含用户自己的 {@code .tmp}）绝不能被误删。
     */
    @Test
    void atomicReplaceCleansUpStaleOwnPatternTmpButKeepsUserFiles() throws Exception {
        Path target = dir.resolve("app.txt");
        // 匹配 <name>.<pid>-<nanoTime>.tmp 的崩溃残留，压到新鲜度阈值之外
        Path stale = dir.resolve("app.txt.12345-987654321.tmp");
        Files.writeString(stale, "half-written-by-crashed-process");
        Files.setLastModifiedTime(stale, java.nio.file.attribute.FileTime.fromMillis(
                System.currentTimeMillis() - java.util.concurrent.TimeUnit.HOURS.toMillis(2)));
        // 不匹配本仓命名模式的用户文件
        Path userTmp = dir.resolve("important.tmp");
        Files.writeString(userTmp, "do-not-delete");
        Path keep = dir.resolve("notes.txt");
        Files.writeString(keep, "do-not-delete-either");

        PathSafety.atomicReplace(target, "new-content");

        assertFalse(Files.exists(stale),
                "匹配本仓命名模式的陈旧 .tmp 残留应被顺手清理(否则被 Glob/Grep 扫出、污染 git status)");
        assertTrue(Files.exists(userTmp), "不匹配模式的用户 .tmp 绝不能被误删");
        assertTrue(Files.exists(keep), "普通文件绝不能被误删");
        assertEquals("new-content", Files.readString(target), "原子替换本身仍须正确写入目标");
    }

    /**
     * 6.3 的反向守护：刚创建（新鲜）的同模式临时文件可能正被<b>另一个并发进程</b>写入，
     * 清理逻辑不得把它删掉 —— 否则修 6.3 会引入"并发编辑互相破坏"的回归。
     */
    @Test
    void atomicReplaceKeepsFreshConcurrentTmp() throws Exception {
        Path target = dir.resolve("app.txt");
        Path fresh = dir.resolve("app.txt.12345-987654321.tmp");
        Files.writeString(fresh, "another-process-is-writing");

        PathSafety.atomicReplace(target, "new-content");

        assertTrue(Files.exists(fresh),
                "新鲜的同模式 .tmp 可能属于正在写的并发进程,不得误删(新鲜度保护)");
        assertEquals("new-content", Files.readString(target));
    }

    @Test
    void resolveInsideReturnsNormalizedAbsolutePath() throws Exception {
        Path nested = dir.resolve("sub").resolve("..").resolve("sub").resolve("a.txt");
        Path resolved = PathSafety.resolveInside(dir, nested.toString());

        assertTrue(resolved.isAbsolute());
        assertEquals(dir.toAbsolutePath().normalize().resolve("sub").resolve("a.txt"), resolved);
    }

    @Test
    void atomicReplaceFromReplacesContentAndCleansStaleTmp() throws Exception {
        Path target = dir.resolve("restore.txt");
        Files.writeString(target, "old");
        Path source = dir.resolve("blob.bin");
        Files.writeString(source, "restored");
        Path stale = dir.resolve("restore.txt.12345-987654321.tmp");
        Files.writeString(stale, "stale-leftover");
        Files.setLastModifiedTime(stale, java.nio.file.attribute.FileTime.fromMillis(
                System.currentTimeMillis() - java.util.concurrent.TimeUnit.HOURS.toMillis(2)));

        PathSafety.atomicReplaceFrom(target, source);

        assertEquals("restored", Files.readString(target));
        assertEquals("restored", Files.readString(source), "源文件应保持不动");
        assertFalse(Files.exists(stale), "替换成功后应清理同目录陈旧 .tmp");
    }

    @Test
    void atomicReplaceFromPreservesFileAttributes() throws Exception {
        Path target = dir.resolve("restore-attrs.txt");
        Files.writeString(target, "old");
        Path source = dir.resolve("blob.bin");
        Files.writeString(source, "new");
        boolean windows = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win");
        if (windows) {
            java.nio.file.attribute.DosFileAttributeView dos = Files.getFileAttributeView(
                    target, java.nio.file.attribute.DosFileAttributeView.class);
            Assumptions.assumeTrue(dos != null, "本环境无 DOS 属性视图,跳过");
            dos.setHidden(true);
            assertTrue(dos.readAttributes().isHidden(), "前置:隐藏属性应已设置");

            PathSafety.atomicReplaceFrom(target, source);

            assertTrue(dos.readAttributes().isHidden(), "还原覆盖后隐藏属性必须保留");
            assertEquals("new", Files.readString(target));
        } else {
            java.util.Set<java.nio.file.attribute.PosixFilePermission> perms =
                    java.util.EnumSet.of(
                            java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                            java.nio.file.attribute.PosixFilePermission.OWNER_WRITE,
                            java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE);
            try {
                Files.setPosixFilePermissions(target, perms);
            } catch (UnsupportedOperationException e) {
                Assumptions.abort("本环境无 POSIX 权限视图,跳过");
            }
            assertEquals(perms, Files.getPosixFilePermissions(target), "前置:权限位应已设置");

            PathSafety.atomicReplaceFrom(target, source);

            assertEquals(perms, Files.getPosixFilePermissions(target), "还原覆盖后权限位必须保留");
            assertEquals("new", Files.readString(target));
        }
    }

    @Test
    void atomicReplaceFromFailureCleansTmpSibling() throws Exception {
        Path target = dir.resolve("ro-restore.txt");
        Files.writeString(target, "original");
        Path source = dir.resolve("blob.bin");
        Files.writeString(source, "new");

        java.nio.file.attribute.DosFileAttributeView dos = Files.getFileAttributeView(
                target, java.nio.file.attribute.DosFileAttributeView.class);
        Assumptions.assumeTrue(dos != null, "本环境无 DOS 属性视图(非 Windows),跳过");
        dos.setReadOnly(true);
        try {
            assertThrows(java.io.IOException.class, () -> PathSafety.atomicReplaceFrom(target, source));
            assertEquals("original", Files.readString(target), "失败时目标内容不得变化");
            try (var leftovers = Files.list(dir)) {
                assertTrue(leftovers.noneMatch(p -> p.getFileName().toString().endsWith(".tmp")),
                        "替换失败后临时文件必须被清理");
            }
        } finally {
            dos.setReadOnly(false);
        }
    }

    @Test
    void atomicReplaceCleanupSkipsNonMatchingStaleFilesAndDirectories() throws Exception {
        Path target = dir.resolve("clean.txt");
        Path staleUser = dir.resolve("important.tmp");
        Files.writeString(staleUser, "user");
        Path staleOdd = dir.resolve("report.123-456.tmp.bak");
        Files.writeString(staleOdd, "user2");
        Path staleDir = dir.resolve("images.123-456.tmp");
        Files.createDirectory(staleDir);
        long old = System.currentTimeMillis() - java.util.concurrent.TimeUnit.HOURS.toMillis(2);
        Files.setLastModifiedTime(staleUser, java.nio.file.attribute.FileTime.fromMillis(old));
        Files.setLastModifiedTime(staleOdd, java.nio.file.attribute.FileTime.fromMillis(old));
        Files.setLastModifiedTime(staleDir, java.nio.file.attribute.FileTime.fromMillis(old));

        PathSafety.atomicReplace(target, "ok");

        assertTrue(Files.exists(staleUser), "不匹配命名模式的陈旧 .tmp 不得误删");
        assertTrue(Files.exists(staleOdd), "不匹配命名模式的陈旧文件不得误删");
        assertTrue(Files.exists(staleDir), "即使匹配命名模式，目录也不得被当普通临时文件删除");
    }

    @Test
    void uniqueTempSiblingWithoutFileNameUsesJccPrefix() {
        Path root = dir.toAbsolutePath().getRoot();
        Path tmp = PathSafety.uniqueTempSibling(root);

        assertTrue(tmp.getFileName().toString().startsWith("jcc."),
                "目标没有文件名时临时名应以 jcc 为前缀，实际: " + tmp);
        assertTrue(tmp.getFileName().toString().endsWith(".tmp"));
    }

    @Test
    void isInsideWithNoExistingAncestorFallsBackToLexicalComparison() throws Exception {
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        Assumptions.assumeTrue(os.contains("win"), "仅 Windows 存在无祖先的未挂载盘符路径");
        Path missingRoot = null;
        for (char drive = 'Z'; drive >= 'D'; drive--) {
            Path candidate = Path.of(drive + ":\\");
            if (!Files.exists(candidate)) {
                missingRoot = candidate;
                break;
            }
        }
        Assumptions.assumeTrue(missingRoot != null, "未找到空闲盘符，跳过");
        Path target = missingRoot.resolve("jcc-ghost").resolve("a.txt");

        assertFalse(PathSafety.isInside(dir, target),
                "无已存在祖先时只能退回词法比较：不同盘符不在 cwd 内");
        assertTrue(PathSafety.isInside(missingRoot.resolve("jcc-ghost"), target),
                "无已存在祖先时同盘符前缀应判为内");
    }

    @Test
    void containedWalkAndFilterSkipEscapedDirectorySubtree() throws Exception {
        Path cwd = Files.createDirectories(dir.resolve("walk-proj"));
        Path inside = Files.createDirectories(cwd.resolve("inside"));
        Files.writeString(inside.resolve("ok.txt"), "ok");
        Path outside = Files.createDirectories(dir.resolve("walk-outside"));
        Files.writeString(outside.resolve("secret.txt"), "secret");
        Path escape = dirLinkTo(cwd.resolve("escape"), outside);
        try {
            try (var stream = PathSafety.containedWalk(cwd, cwd)) {
                var paths = stream.toList();
                assertTrue(paths.contains(inside.resolve("ok.txt")), "cwd 内文件应正常返回");
                assertFalse(paths.stream().anyMatch(p -> p.startsWith(escape)),
                        "指向 cwd 外的目录链接及其子孙不应出现在遍历结果中");
            }

            var filter = PathSafety.subtreeContainmentFilter(cwd);
            assertTrue(filter.test(inside), "cwd 内普通目录应放行");
            assertTrue(filter.test(inside.resolve("ok.txt")), "cwd 内普通文件应放行");
            assertFalse(filter.test(escape), "越界目录本身应被拒绝");
            assertFalse(filter.test(escape.resolve("secret.txt")), "越界目录的子树应被传染拒绝");
            assertFalse(filter.test(escape.resolve("nested")), "越界目录下的子目录应被拒绝并入集");
            assertFalse(filter.test(escape.resolve("nested").resolve("x.txt")),
                    "越界目录更深层子孙同样应被拒绝");
        } finally {
            Files.deleteIfExists(escape);
        }
    }
}
