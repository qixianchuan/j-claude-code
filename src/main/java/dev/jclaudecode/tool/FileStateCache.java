package dev.jclaudecode.tool;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 会话级"已读文件"状态(ADR-003 Edit 契约的 read-before-write):
 * Read 成功时记录 路径 → (mtime,size);Edit 前比对,文件在读取后被改动则拒绝。
 * 参照官方 FileStateCache:单次会话/query 内缓存文件状态(notes/05)。
 */
public final class FileStateCache {

    public record FileState(long mtimeMillis, long size) {
    }

    private final Map<Path, FileState> states = new ConcurrentHashMap<>();

    public void markRead(Path path, long mtimeMillis, long size) {
        states.put(path.toAbsolutePath().normalize(), new FileState(mtimeMillis, size));
    }

    public FileState get(Path path) {
        return states.get(path.toAbsolutePath().normalize());
    }

    /** 文件是否在"被读过且未被外部改动"的状态。 */
    public boolean isFresh(Path path, long currentMtime) {
        FileState state = get(path);
        return state != null && state.mtimeMillis == currentMtime;
    }
}
