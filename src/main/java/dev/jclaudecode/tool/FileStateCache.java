package dev.jclaudecode.tool;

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
        states.put(path.toAbsolutePath().normalize(), new FileState(mtimeMillis, size, contentHash));
    }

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
