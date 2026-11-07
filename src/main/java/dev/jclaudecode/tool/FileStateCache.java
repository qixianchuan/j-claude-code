package dev.jclaudecode.tool;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 会话级"已读文件"状态(ADR-003 Edit 契约的 read-before-write):
 * Read 成功时记录 路径 → (mtime,size);Edit 前比对,文件在读取后被改动则拒绝。
 * 参照官方 FileStateCache:单次会话/query 内缓存文件状态(notes/05)。
 *
 * 设计取舍:
 * - 记 mtime + size <b>再加一份内容指纹</b>(round 497):前两者挡不住"同大小改写 +
 *   mtime 粒度粗"这两类外部改动(详见 {@link FileFingerprint}),单靠它们会让 Edit
 *   把外部改动静默覆盖。指纹只存 64 字符十六进制串,不占什么内存。
 *   指纹为 {@code null} 表示"本次无法校验"(超大文件/读失败),此时退回 mtime+size 口径 ——
 *   <b>调用方不得把 null 当作"内容一致"</b>。
 * - 键统一为 {@code toAbsolutePath().normalize()}:Read 传入相对路径、Edit 传入解析后的
 *   绝对路径时必须命中同一条记录,否则 read-before-write 会永远判定"没读过"。
 * - 用 {@link ConcurrentHashMap}:工具理论上可并发执行,缓存不得成为竞态源。
 *
 * 协作:Read 成功后 {@link #markRead},Write 落盘后 {@link #markRead}(写后真实 mtime),
 * Edit 校验时用 {@link #isFresh} / {@link #get}。
 */
public final class FileStateCache {

    /**
     * 一次"读"或"写"后记录的文件指纹。
     *
     * @param mtimeMillis 最后修改时间(epoch 毫秒)
     * @param size        字节数
     * @param contentHash 内容 SHA-256(小写十六进制);{@code null} = 本次未计算
     *                    (超大文件/读失败),调用方须退回 mtime+size 口径而不得当作一致
     */
    public record FileState(long mtimeMillis, long size, String contentHash) {

        /** 兼容构造:只有 mtime+size(内容指纹未知)。 */
        public FileState(long mtimeMillis, long size) {
            this(mtimeMillis, size, null);
        }
    }

    /** 路径 → 指纹;键一律是规范化后的绝对路径。 */
    private final Map<Path, FileState> states = new ConcurrentHashMap<>();

    /**
     * R542(P3-3)：条目上限。这是 R518 批次 2 就记进台账、但**代码一直未落地**的项
     *（docs/工程记录-迭代过程.md 至今还把它列在 P2 挂账里）。
     *
     * <p>不封顶的后果：长会话/自动化跑批下每个编辑过的文件都占一条（含 64 位内容指纹串），
     * 进程生命周期内单调增长。丢最旧条目不影响正确性 —— 缓存仅用于“是否被外部修改”判定，
     * 丢了的文件下一次 Read/Edit 会重新登记（代价仅是一次判定变成“无基准”）。
     */
    static final int MAX_ENTRIES = 4000;

    /** 插入/刷新顺序队列，仅用于超限丢弃（重复登记会多次入队，弹出时靠 remove 幂等去重）。 */
    private final java.util.Deque<Path> insertionOrder = new java.util.concurrent.ConcurrentLinkedDeque<>();

    /**
     * 记录(或刷新)一个文件的指纹。
     *
     * <p>调用方必须传<b>当下的真实</b> mtime:Read 传读时的、Write/Edit 传写后的。
     * 传写前的值会让紧随其后的第二次 Edit 被误判为"被外部修改过"。
     *
     * @param path        目标文件(相对/绝对均可,内部统一规范化)
     * @param mtimeMillis 文件最后修改时间(epoch 毫秒)
     * @param size        文件字节数
     */
    public void markRead(Path path, long mtimeMillis, long size) {
        markRead(path, mtimeMillis, size, null);
    }

    /**
     * 记录(或刷新)一个文件的指纹,含内容 SHA-256(round 497)。
     *
     * @param path        目标文件(相对/绝对均可,内部统一规范化)
     * @param mtimeMillis 文件最后修改时间(epoch 毫秒)
     * @param size        文件字节数
     * @param contentHash 内容指纹;{@code null} 表示本次未计算(调用方须退回 mtime+size 口径)
     */
    public void markRead(Path path, long mtimeMillis, long size, String contentHash) {
        Path key = path.toAbsolutePath().normalize();
        states.put(key, new FileState(mtimeMillis, size, contentHash));
        insertionOrder.addLast(key);
        // 护栏：超限按最早插入丢弃；只在确实超限时才弹，正常情况下这一步零开销
        while (states.size() > MAX_ENTRIES) {
            Path oldest = insertionOrder.pollFirst();
            if (oldest == null) {
                break;
            }
            states.remove(oldest);
        }
    }

    /**
     * <b>R548 复核结论：大小写不需要额外折叠，此处刻意不做。</b>
     *
     * <p>本轮审查曾怀疑"Windows 上 {@code readme.md} 与 {@code README.md} 会各查一条记录，
     * 导致 {@code Read} 后 {@code Edit} 误报『请先 Read』"。实测推翻了该假设：
     * <pre>
     *   C:\...\README.md   与 C:\...\readme.md
     *     toString 相等 = false      ← 字面确实不同
     *     Path.equals  = true        ← 但 WindowsPath.equals 自己就折叠大小写
     * </pre>
     * JDK 的 {@code WindowsPath.equals} 逐段比较时调用 {@code String.equalsIgnoreCase}
     * （{@code WindowsFileSystem} 按平台的 case-sensitive 标志决定），因此以
     * {@code Path} 为键的 {@code ConcurrentHashMap} 本来就把两种写法视为同一个键。
     * 同理 macOS 默认的 HFS+/APFS 走 {@code UnixPath} 且 {@code caseSensitive=false} 分支。
     *
     * <p><b>所以不要在这里加 {@code toLowerCase} 折叠</b>：那会把键换成一个小写路径，
     * 与真实文件名脱节（后续任何用到键字面的地方都拿不到真实大小写），
     * 而对区分大小写的文件系统（Linux ext4）还会把两个不同文件错误合并。
     * 记录在此是为了让下一个人不要"再修一次"这个不存在的缺陷。
     */

    /**
     * 取已记录的指纹。
     *
     * @param path 目标文件
     * @return 已记录则返回对应指纹;从未读过返回 {@code null}
     */
    public FileState get(Path path) {
        return states.get(path.toAbsolutePath().normalize());
    }

    /**
     * 文件是否仍处于"被读过且未被外部改动"的状态。
     *
     * @param path         目标文件
     * @param currentMtime 当下的 mtime
     * @return true 表示读过且 mtime 未变;未读过或已变化返回 false
     */
    public boolean isFresh(Path path, long currentMtime) {
        FileState state = get(path);
        return state != null && state.mtimeMillis == currentMtime;
    }
}
