package dev.jclaudecode.tool;

import java.nio.file.Path;

/**
 * 工具调用上下文(ADR-003):工作目录 + 会话级文件状态缓存(read-before-write)。
 * 会话的 cwd 状态(如 Bash 的 cd 延续)由 loop 持有并在调用前更新进来。
 */
public record ToolContext(Path cwd, FileStateCache fileState) {

    public ToolContext(Path cwd) {
        this(cwd, new FileStateCache());
    }
}
