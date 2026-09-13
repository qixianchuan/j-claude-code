package dev.jclaudecode.tool;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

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
     * <p>先做词法 {@code normalize()} 快速判否,再对已存在的路径解析真实路径
     * ({@link Path#toRealPath()}),防止 cwd 内的符号链接指向 cwd 之外
     * (词法 normalize 不解析链接,单纯 startsWith 会被 {@code link -> /etc/passwd} 绕过)。
     *
     * <p>target 尚不存在时(如 Write 新建文件)无法解析真实路径,退化为校验其
     * 最近的已存在祖先目录 —— 保证"新建文件的父目录"本身未被链接到 cwd 外。
     *
     * <p>真实路径解析失败(权限不足、悬空链接)时保守返回 false:拿不到证据就拒绝,
     * 不能因为一次 IO 失败就放行可能的越界写入。
     *
     * @param cwd    工作目录
     * @param target 待判定的目标路径
     * @return true 表示目标确实位于 cwd 内
     */
    public static boolean isInside(Path cwd, Path target) {
        Path root = cwd.toAbsolutePath().normalize();
        Path normalized = target.normalize();
        // 第一道:纯词法快速判否。绝大多数越界请求在这一步就被挡掉,无需任何 IO。
        if (!normalized.startsWith(root)) {
            return false;
        }
        // 第二道:沿路径向上找到"最近的已存在祖先"作为锚点,再解析它的真实路径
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
}