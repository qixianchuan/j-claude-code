package dev.jclaudecode.tool;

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

    /** target 是否落在 cwd 内(规范化比较)。 */
    public static boolean isInside(Path cwd, Path target) {
        return target.normalize().startsWith(cwd.toAbsolutePath().normalize());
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