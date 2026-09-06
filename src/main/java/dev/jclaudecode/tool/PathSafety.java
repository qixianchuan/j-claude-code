package dev.jclaudecode.tool;

import java.nio.file.Path;

/**
 * 路径安全(FR-22):文件工具默认只能操作 cwd 内的路径,越界一律拒绝并给可读错误。
 */
public final class PathSafety {

    private PathSafety() {
    }

    /**
     * 把用户给的路径解析为 cwd 内的绝对路径;越界抛 ToolException。
     * 传 true 给 Bash 这类命令串?不 —— 本方法只服务文件工具(file_path/path)。
     */
    public static Path resolveInside(Path cwd, String userPath) throws ToolException {
        if (userPath == null || userPath.isBlank()) {
            throw new ToolException("缺少文件路径(file_path/path 不能为空)。");
        }
        Path root = cwd.toAbsolutePath().normalize();
        Path target = root.resolve(userPath).normalize();
        if (!target.startsWith(root)) {
            throw new ToolException("路径在工作目录之外,已拒绝: " + userPath
                    + "(目录外操作需额外权限,v0.1 不支持)");
        }
        return target;
    }
}
