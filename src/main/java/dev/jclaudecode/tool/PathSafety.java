package dev.jclaudecode.tool;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.stream.Stream;

/**
 * 路径安全(FR-22 / notes/13 D6):
 * - 文件工具默认只能操作 cwd 内的路径,越界拒绝并给可读错误;
 * - 拆出 resolve()(纯解析)+ isInside()(判定),供需要动态询问的场景(如 Read 越界)使用。
 *
 * 为什么要拆两步:{@code resolve} 只做词法归一化,不判越界;是否越界、越界后是拒绝还是
 * 询问,是策略问题。Read 选择"越界就问用户",Edit/Write/Glob/Grep 选择"越界直接拒绝",
 * 两者共用同一套解析与判定,只是组合方式不同。
 */
public final class PathSafety {

    private PathSafety() {
    }

    /**
     * 纯解析:把用户给的路径归一化为 cwd 下的绝对路径,不校验越界(由调用方决定策略)。
     *
     * <p>两次 {@code normalize()} 不可省:先归一化 cwd 去掉其中的 "." / "..",再归一化拼接
     * 结果把 {@code ../..} 这类上跳折叠掉 —— 只做后一次的话,{@code cwd} 自身带 ".." 时
     * 会得到错误的根。
     *
     * <p>解析失败(Windows 下 {@code a:b}、{@code *}、{@code |} 等非法字符会抛
     * {@link java.nio.file.InvalidPathException},属未检查异常)统一转成
     * {@link ToolException}(审查 round 488):否则模型只会收到"工具执行内部错误:
     * InvalidPathException",既看不懂也无法据以纠正。
     *
     * @param cwd      工作目录
     * @param userPath 用户给的路径(相对或绝对均可)
     * @return 归一化后的绝对路径
     * @throws ToolException userPath 为 null/空白,或含平台不允许的非法字符
     */
    public static Path resolve(Path cwd, String userPath) throws ToolException {
        if (userPath == null || userPath.isBlank()) {
            throw new ToolException("缺少文件路径(file_path/path 不能为空)。");
        }
        try {
            return cwd.toAbsolutePath().normalize().resolve(userPath).normalize();
        } catch (java.nio.file.InvalidPathException e) {
            throw new ToolException("路径含非法字符,无法解析: " + userPath);
        }
    }

    /**
     * target 是否落在 cwd 内。
     *
     * <p>沿路径向上找到"最近的已存在祖先"作为锚点,解析其真实路径
     * ({@link Path#toRealPath()})与 cwd 的真实路径比较:词法 normalize 不解析链接,
     * 单纯 startsWith 会被 {@code link -> /etc/passwd} 绕过。
     *
     * <p><b>为什么不做"词法不在 root 下就快速判否"</b>(挂账 5/notes/428 误拒,本轮修复):
     * cwd 自身可能经符号链接进入(POSIX symlink / Windows junction)。此时指向
     * <b>同一真实目录</b>的绝对路径词法上不在 root 下 —— 快速判否会把合法访问误拒。
     * 词法前缀不再是可靠判据,统一由真实路径比较定论;代价是真越界的判定从"0 次 IO"
     * 变为"沿链 1 次 exists + ≤2 次 toRealPath",而拒绝路径本就要弹确认/报错,不敏感。
     *
     * <p>target 尚不存在时(如 Write 新建文件)无法解析真实路径,退化为校验其
     * 最近的已存在祖先目录 —— 保证"新建文件的父目录"本身未被链接到 cwd 外。
     *
     * <p>真实路径解析失败(权限不足、悬空链接)时保守返回 false:拿不到证据就拒绝,
     * 不能因为一次 IO 失败就放行可能的越界写入。
     *
     * @param cwd    工作目录
     * @param target 待判定的目标路径(调用方均传绝对路径;相对路径按进程工作目录解析)
     * @return true 表示目标确实位于 cwd 内
     */
    public static boolean isInside(Path cwd, Path target) {
        Path root = cwd.toAbsolutePath().normalize();
        Path normalized = target.normalize();
        // 沿路径向上找"最近的已存在祖先"作为锚点 —— 不做词法快速判否(见 Javadoc)
        Path anchor = normalized;
        while (anchor != null && !Files.exists(anchor)) {
            anchor = anchor.getParent();
        }
        if (anchor == null) {
            return normalized.startsWith(root);
        }
        try {
            return anchor.toRealPath().startsWith(root.toRealPath());
        } catch (IOException e) {
            // 真实路径解析失败(权限不足/悬空链接)→ 保守拒绝
            return false;
        }
    }

    /**
     * 把用户给的路径解析为 cwd 内的绝对路径;越界抛 ToolException。
     * 供默认严格策略的文件工具(Edit/Write/Glob/Grep)使用。
     *
     * @param cwd      工作目录
     * @param userPath 用户给的路径(相对或绝对)
     * @return 已确认位于 cwd 内的绝对路径
     * @throws ToolException userPath 为空,或解析结果落在 cwd 之外(含链接越界)
     */
    public static Path resolveInside(Path cwd, String userPath) throws ToolException {
        Path target = resolve(cwd, userPath);
        if (!isInside(cwd, target)) {
            throw new ToolException("路径在工作目录之外,已拒绝: " + userPath
                    + "(目录外操作需额外权限)");
        }
        return target;
    }

    /**
     * 目标同目录下的唯一临时文件路径(R523,审查挂账:固定 {@code <目标>.tmp} 的并发缺陷)。
     *
     * <p><b>要堵什么</b>:Edit/Write 的原子落盘是"写同目录临时文件 → ATOMIC_MOVE 覆盖目标"。
     * 临时名若固定成 {@code <目标>.tmp},跨进程/跨线程并发编辑<b>同一个</b>文件时会共用同一条
     * tmp 路径:后写者把前者的内容覆盖掉,或前者的 move 把后者的 tmp 移走、让后者撞
     * {@code NoSuchFileException}。两个 jcc 实例(或单实例的并行工具批)同时改
     * {@code pom.xml} 是真实场景,不是理论边缘。
     *
     * <p><b>为什么是 pid + nanoTime</b>:pid 区分不同进程,nanoTime 区分同一进程内的多次调用
     * (单调递增,同进程不会重现),两者合起来对"跨进程"与"同进程并发"都唯一,不需要再加随机数。
     *
     * <p><b>刻意不用 {@link java.nio.file.Files#createTempFile}</b>:它在 POSIX 上按 0600 建
     * 文件,经 ATOMIC_MOVE 之后目标的权限会被静默改成 0600 —— 而 {@code Files.writeString}
     * 走的是进程 umask(通常 0644)。那是个比并发更难发现的回归(权限悄悄收紧,别人突然读不了
     * 你的文件)。自造唯一名 + writeString 保持原有权限语义不变。
     *
     * <p>与目标同目录是为了让 {@code ATOMIC_MOVE} 不跨卷 —— 换到系统临时目录会让原子移动
     * 退化成"复制 + 删",失去原子性。
     *
     * @param target 即将被替换的文件
     * @return 同一目录下、本次调用唯一的临时文件路径(**尚未创建**,由调用方写入)
     */
    public static Path uniqueTempSibling(Path target) {
        Path name = target.getFileName();
        String base = name == null ? "jcc" : name.toString();
        return target.resolveSibling(base + "."
                + java.lang.ProcessHandle.current().pid() + "-" + System.nanoTime() + ".tmp");
    }

    /**
     * R542(P2-6)：文本文件原子替换写的**唯一出口**（Edit/Write/TodoStore/MemoryStore/SettingsManager 均走这里）。
     *
     * <p>为何要收口：同一个“唯一临时名 + ATOMIC_MOVE”的纪律在本仓被抄了四遍
     *（WriteTool/EditTool/R523 一处、TodoStore 一处、MemoryStore 一处、SettingsManager R508 一处），
     * 每抄一遍就漏一个细节：TodoStore 漏了“临时名要唯一”，EditTool 漏了“move 失败要清理”。
     * 失败残留的 {@code <file>.<pid>-<nano>.tmp} 会落在**用户项目目录**里，被后续 Glob/Grep
     * 当普通文件扫出来喂给模型，也让 {@code git status} 变脏。
     *
     * @param target  被替换的文件
     * @param content 完整新内容（整串写，不分块）
     */
    public static void atomicReplace(Path target, CharSequence content) throws IOException {
        Path tmp = uniqueTempSibling(target);
        boolean moved = false;
        try {
            Files.writeString(tmp, content, java.nio.charset.StandardCharsets.UTF_8,
                    java.nio.file.StandardOpenOption.CREATE_NEW);
            moveInto(tmp, target);
            moved = true;
        } finally {
            if (!moved) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // 清理失败不再抛，不掩盖原始异常
                }
            }
        }
    }

    /**
     * R542(P2-7)：把**已存在的源文件**原子地覆盖到目标（/restore 用）。
     *
     * <p>旧实现是 {@code Files.copy(blob, file, REPLACE_EXISTING)} —— 原地截断式覆盖，与本仓
     * R518 给 Write/Edit 立论时写的“中途失败会留下半截文件”相悖；而 /restore 恰恰是用户
     * “改坏了想退回”时走的那条路，中途失败留下的半截比不恢复更糟（blob 已消耗在同一位置，
     * 重试前无法判断当前是旧内容还是半截新内容）。现先 copy 到唯一临时名，再原子移动。
     *
     * @param target 被覆盖的目标
     * @param source 内容源（保留不动）
     */
    public static void atomicReplaceFrom(Path target, Path source) throws IOException {
        Path tmp = uniqueTempSibling(target);
        boolean moved = false;
        try {
            Files.copy(source, tmp, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            moveInto(tmp, target);
            moved = true;
        } finally {
            if (!moved) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // 同上
                }
            }
        }
    }

    /** ATOMIC_MOVE 优先，文件系统不支持时退化为普通替换（仍不会留半截）。 */
    private static void moveInto(Path tmp, Path target) throws IOException {
        try {
            Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * 目录树遍历的统一入口:从 {@code start} 向下 walk,并用 {@link #subtreeContainmentFilter}
     * 锚定到 {@code cwd} 的真实路径边界。
     *
     * <p>与直接 {@code Files.walk(start)} 的区别只有一个:越界目录整树跳过。
     * 调用方仍需自行按文件类型/符号链接过滤(见 GlobTool/GrepTool)。
     *
     * @param cwd   工作目录(越界判定的根)
     * @param start 遍历起点(调用方已确认在 cwd 内)
     * @return 惰性流;调用方负责关闭
     * @throws IOException 起点不可遍历
     */
    public static Stream<Path> containedWalk(Path cwd, Path start) throws IOException {
        return Files.walk(start).filter(subtreeContainmentFilter(cwd));
    }

    /**
     * 目录树遍历的越界锚定过滤器(R521 / notes/430,审查批次 2 P1)。
     *
     * <p><b>要堵什么</b>:round 490 给 Grep/Glob 加的 {@code !Files.isSymbolicLink(p)}
     * 防不住 Windows junction —— 实测 {@code Files.walk} 默认会<b>下钻</b> junction
     * (它在 NOFOLLOW 语义下仍是目录),而 {@code isSymbolicLink} 对 junction 返回
     * <b>false</b>(只认 {@code IO_REPARSE_TAG_SYMLINK})。于是 cwd 内一个指向
     * {@code C:\\Users\\<user>\\.ssh} 的 junction 会让 walker 把区外文件当普通文件
     * 读出来,免确认喂给模型 —— 与 round 490 堵的是同一条越界路径,只是换了链接形态。
     *
     * <p><b>怎么堵</b>:walk 是前序 DFS(父目录先于子条目产出),对每个<b>目录</b>做一次
     * {@link #isInside} 真实路径锚定(junction 链会在 toRealPath 解开),被判越界的目录
     * 记入集合,其子孙按"父目录在集合中"传染跳过 —— 文件不做 realpath(每个文件都做
     * 是两次 syscall/文件,大仓库不可接受;目录数远小于文件数,锚定目录即可覆盖
     * "经链接目录逃逸"这一唯一向量,文件自身的符号链接仍由调用方的
     * {@code isSymbolicLink} 过滤负责)。POSIX 上无 junction,退化为对合法目录的
     * 一次 realpath,无行为变化。
     *
     * <p><b>单次消费</b>:过滤器持有可变逃逸集合,每条 walk 必须新取一个实例,不得复用。
     *
     * @param cwd 工作目录(越界判定的根)
     * @return 用于 {@code Files.walk(...).filter(...)} 的谓词
     */
    public static java.util.function.Predicate<Path> subtreeContainmentFilter(Path cwd) {
        java.util.Set<Path> escaped = new java.util.HashSet<>();
        return p -> {
            Path parent = p.getParent();
            if (parent != null && escaped.contains(parent)) {
                escaped.add(p); // 子树传染:孙辈的父目录未必直接命中,自己入集供更下层判
                return false;
            }
            try {
                if (Files.isDirectory(p, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                        && !isInside(cwd, p)) {
                    escaped.add(p);
                    return false;
                }
            } catch (RuntimeException ignored) {
                // 单个目录 stat 失败(含 UncheckedIOException)按越界处理:拿不到证据就拒绝
                escaped.add(p);
                return false;
            }
            return true;
        };
    }

    /**
     * 递归删除目录树,但<b>不越过 {@code containmentRoot} 的真实路径边界</b>。
     *
     * <p><b>要堵什么</b>:R521/notes/430 已证明 Windows junction 在 NOFOLLOW 语义下仍是目录,
     * {@code Files.walk} 会下钻。清理路径此前直接 {@code walk → sorted(reverse) → delete},
     * 若目录内(或目录本身)有指向区外的 junction,会先删掉目标目录里的真实文件,
     * 再删 junction —— 把“读越界”升级成“删越界”。
     *
     * <p><b>怎么堵</b>:{@code walkFileTree} 不跟随链接;对每个目录再用 {@link #isInside}
     * 做真实路径锚定,越界目录返回 {@code SKIP_SUBTREE} —— 不删其内容,只删 junction 本身
     * (删除 reparse point 不会动目标)。单项删除失败按“留下”处理,不中断其余清理。
     *
     * <p><b>边界</b>:{@code containmentRoot}/{@code dir} 会先归一化;{@code dir} 自身越界时
     * 抛 {@link IOException},调用方按“清理失败”处理 —— 宁可留下,不可误删。
     *
     * @param containmentRoot 允许删除的根(真实路径边界)
     * @param dir             待删除目录(应位于 containmentRoot 内)
     * @throws IOException dir 越界,或根目录不可遍历
     */
    public static void deleteRecursively(Path containmentRoot, Path dir) throws IOException {
        Path root = containmentRoot.toAbsolutePath().normalize();
        Path target = dir.toAbsolutePath().normalize();
        if (!isInside(root, target)) {
            throw new IOException("拒绝删除越界路径: " + target);
        }
        Files.walkFileTree(target, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes attrs) {
                // 根已在上方校验;子目录逐个锚定,junction 链会在 toRealPath 解开
                if (!d.equals(target) && !isInside(root, d)) {
                    // 只删链接本身(reparse point),不进入目标;
                    // 不能只靠 postVisitDirectory —— 实测返回 SKIP_SUBTREE 后不保证回调它,
                    // 残留的 junction 会让父目录非空、整体清理失败。
                    deleteQuietly(d);
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                deleteQuietly(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) throws IOException {
                if (file.equals(target)) {
                    throw exc; // 根不可遍历:保留原有“清理失败”语义
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path d, IOException exc) {
                deleteQuietly(d);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /** 单项删除:失败只留下,不中断整树清理。 */
    private static void deleteQuietly(Path p) {
        try {
            Files.deleteIfExists(p);
        } catch (IOException ignored) {
            // 删不掉就留下(权限/占用),不影响其余项
        }
    }
}
