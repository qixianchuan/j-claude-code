package dev.jclaudecode.tool;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 路径安全(FR-22 / notes/13 D6):
 * - 文件工具默认只能操作 cwd 内的路径,越界拒绝并给可读错误;
 * - 拆出 resolve()(纯解析)+ isInside()(判定),供需要动态询问的场景(如 Read 越界)使用。
 */
public final class PathSafety {

    private PathSafety() {
    }

    /** 纯解析:cwd 内相对路径归一化为绝对路径,不校验越界(由调用方决定策略)。 */
    public static Path resolve(Path cwd, String userPath) throws ToolException {
        if (userPath == null || userPath.isBlank()) {
            throw new ToolException("缺少文件路径(file_path/path 不能为空)。");
        }
        return cwd.toAbsolutePath().normalize().resolve(userPath).normalize();
    }

    /**
     * target 是否落在 cwd 内。
     *
     * <p>先做词法 {@code normalize()} 快速判否,再对已存在的路径解析真实路径
     * ({@link Path#toRealPath()}),防止 cwd 内的符号链接指向 cwd 之外
     * (词法 normalize 不解析链接,单纯 startsWith 会被 {@code link -> /etc/passwd} 绕过)。
     *
     * <p>target 尚不存在时(如 Write 新建文件)无法解析真实路径,退化为校验其
     * 最近的已存在祖先目录 —— 保证"新建文件的父目录"本身未被链接到 cwd 外。
     *
     * @param cwd    工作目录
     * @param target 待判定的目标路径
     * @return true 表示目标确实位于 cwd 内
     */
    public static boolean isInside(Path cwd, Path target) {
        Path root = cwd.toAbsolutePath().normalize();
        Path normalized = target.normalize();
        if (!normalized.startsWith(root)) {
            return false;
        }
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
     */
    public static Path resolveInside(Path cwd, String userPath) throws ToolException {
        Path target = resolve(cwd, userPath);
        if (!isInside(cwd, target)) {
            throw new ToolException("路径在工作目录之外,已拒绝: " + userPath
                    + "(目录外操作需额外权限)");
        }
        return target;
    }
}