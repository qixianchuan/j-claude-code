package dev.jclaudecode.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 项目约定文件加载(notes/366,阶段十 G55;学自 AGENTS.md / GEMINI.md / CLAUDE.md 的
 * 分层约定文件模式,已成一行业事实标准)。
 *
 * <p><b>与 memory 工具的分工</b>:memory(notes/326)是模型<b>主动</b>读写的沉淀,
 * 按需检索;本类是<b>声明式</b>约定——用户把"这个项目怎么干活"写成文件,
 * 加载器保证它进入上下文,不依赖模型想起来去读。两者互补,不互相替代。</p>
 *
 * <p><b>三层查找</b>(与 CLAUDE.md 同构):
 * <ol>
 *   <li>全局 {@code ~/.jclaudecode/JCC.md} —— 会话启动即加载(个人偏好跨项目复用);</li>
 *   <li>项目根 {@code <cwd>/JCC.md} —— 会话启动即加载(团队约定随仓库走);</li>
 *   <li>子目录 {@code <cwd>/**&#47;JCC.md} —— <b>按需</b>加载:只有当 Read 工具触达该目录下的
 *       文件时才注入(notes/364 同款"渐进式披露"思路)。启动即加载全部子目录的约定
 *       会让上下文被无关目录的约定淹没,这正是分层设计要避免的。</li>
 * </ol>
 *
 * <p><b>限额</b>:单文件截断到 {@link #MAX_FILE_CHARS}(带标注),防止一个失控的约定文件
 * 挤爆上下文——与 MemoryStore 的注入截断同一纪律。
 */
public final class ProjectContext {

    /** 约定文件的固定文件名(全局/项目根/子目录同一名字,降低认知负担)。 */
    public static final String FILE_NAME = "JCC.md";
    /** 单个约定文件的注入上限(字符);超出截断并标注,全文让模型按需 Read。 */
    public static final int MAX_FILE_CHARS = 4000;
    /** 全局目录名(与 MemoryStore 的全局作用域同目录,~/.jclaudecode/)。 */
    private static final String GLOBAL_DIR = ".jclaudecode";

    private ProjectContext() {
    }

    /**
     * 启动段:全局 + 项目根两层,会话开始即注入。
     *
     * @param cwd 项目工作目录
     * @return 组合好的约定段;两层都不存在时返回 null(调用方跳过注入,与 Skills 同口径)
     */
    public static String bootSection(Path cwd) {
        return bootSectionTrusted(cwd, dev.jclaudecode.JccPaths.globalAssetDir());
    }

    /**
     * 启动段(测试接缝):全局目录可注入,测试不必改 {@code user.home} 系统属性。
     *
     * @param cwd       项目工作目录
     * @param globalDir 全局目录(~/.jclaudecode 的替代注入点)
     * @return 组合好的约定段;两层都不存在时返回 null
     */
    static String bootSection(Path cwd, Path globalDir) {
        List<Path> files = new ArrayList<>();
        Path global = globalDir.resolve(FILE_NAME);
        if (Files.isRegularFile(global)) {
            files.add(global);
        }
        Path project = cwd.resolve(FILE_NAME);
        if (Files.isRegularFile(project)) {
            files.add(project);
        }
        return sectionFor(files);
    }

    /** 生产入口：全局 + 已授权项目根 JCC.md；未授权项目文件跳过。 */
    private static String bootSectionTrusted(Path cwd, Path globalDir) {
        List<Path> files = new ArrayList<>();
        Path global = globalDir.resolve(FILE_NAME);
        if (Files.isRegularFile(global)) {
            files.add(global);
        }
        Path project = cwd.resolve(FILE_NAME);
        if (Files.isRegularFile(project)
                && dev.jclaudecode.tool.ProjectTrust.isPromptFileTrusted(project)) {
            files.add(project);
        }
        return sectionFor(files);
    }

    /**
     * 生产入口：按项目提示词信任门过滤子目录 JCC.md（未授权文件不注入、不占用 seen）。
     *
     * @param cwd     项目工作目录
     * @param touched 被 Read 触达的文件
     * @param seen    会话级已注入集合
     * @return 新发现的约定段；无新发现/未授权返回 null
     */
    public static String subdirectorySectionTrusted(Path cwd, Path touched, Set<Path> seen) {
        if (touched == null) {
            return null;
        }
        Path normalized = touched.toAbsolutePath().normalize();
        Path root = cwd.toAbsolutePath().normalize();
        if (!normalized.startsWith(root) || normalized.equals(root)) {
            return null;
        }
        List<Path> found = new ArrayList<>();
        Path dir = normalized.getParent();
        while (dir != null && !dir.equals(root)) {
            Path convention = dir.resolve(FILE_NAME);
            if (Files.isRegularFile(convention)
                    && dev.jclaudecode.tool.ProjectTrust.isPromptFileTrusted(convention)
                    && seen.add(convention)) {
                found.add(convention);
            }
            dir = dir.getParent();
        }
        return sectionFor(found);
    }

    /**
     * 子目录按需段:Read 工具触达 {@code touchedFile} 时,查它所在目录链上(从父目录向上、
     * 到 cwd 为止、不含 cwd——cwd 层已由 {@link #bootSection} 覆盖)尚未注入过的 JCC.md。
     *
     * <p><b>seen 集合由调用方持有</b>(AgentLoop 会话级):本方法把新注入的路径加入 seen,
     * 同一目录的约定在一次会话内只注入一次。触达文件在 cwd 之外时直接返回 null——
     * 仓库外的约定文件不属于本会话语义。
     *
     * @param cwd     项目工作目录
     * @param touched 被 Read 触达的文件
     * @param seen    会话级"已注入"集合(本方法会向其添加新注入项)
     * @return 新发现的约定段;无新发现返回 null
     */
    public static String subdirectorySection(Path cwd, Path touched, Set<Path> seen) {
        if (touched == null) {
            return null;
        }
        Path normalized = touched.toAbsolutePath().normalize();
        Path root = cwd.toAbsolutePath().normalize();
        if (!normalized.startsWith(root) || normalized.equals(root)) {
            return null;
        }
        List<Path> found = new ArrayList<>();
        // 从触达文件的父目录向上走到 cwd(不含 cwd);先近后远,近处的约定更具体
        Path dir = normalized.getParent();
        while (dir != null && !dir.equals(root)) {
            Path convention = dir.resolve(FILE_NAME);
            if (Files.isRegularFile(convention) && seen.add(convention)) {
                found.add(convention);
            }
            dir = dir.getParent();
        }
        return sectionFor(found);
    }

    /**
     * 把若干约定文件装配成一个注入段;空列表返回 null。
     *
     * <p>每份约定带来源标注——模型需要知道"这是全局偏好还是本项目约定",
     * 冲突时才知道该听谁的(项目级覆盖全局级,与配置分层同语义)。
     *
     * @param files 约定文件列表(按注入优先级排序)
     * @return 组合段;空列表返回 null
     */
    static String sectionFor(List<Path> files) {
        if (files == null || files.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder("## 项目约定(JCC.md)\n\n");
        sb.append("以下是用户为本项目/环境预置的约定,请在本会话中遵守:")
                .append("项目级与全局级冲突时,以项目级为准。\n");
        for (Path file : files) {
            sb.append("\n### ").append(labelFor(file)).append('\n');
            sb.append(readTruncated(file)).append('\n');
        }
        return sb.toString().stripTrailing();
    }

    /** 来源标注:全局层标"全局",其余直接展示完整路径(项目级/子目录级一眼可辨)。 */
    private static String labelFor(Path file) {
        Path normalized = file.toAbsolutePath().normalize();
        Path parent = normalized.getParent();
        if (parent != null && parent.endsWith(GLOBAL_DIR)) {
            return "全局(" + normalized + ")";
        }
        return normalized.toString();
    }

    /** 读文件并截断到 {@link #MAX_FILE_CHARS};读取失败返回可读的错误说明(不让注入炸掉会话)。 */
    private static String readTruncated(Path file) {
        String content;
        boolean truncated;
        try {
            // 第 21 批:只读前 MAX_FILE_CHARS+1 个字符,不再为 4000 字符约定预览整读整个 JCC.md。
            dev.jclaudecode.tool.TextFilePrefix.Result prefix =
                    dev.jclaudecode.tool.TextFilePrefix.read(file, MAX_FILE_CHARS);
            content = prefix.text();
            truncated = prefix.truncated();
        } catch (IOException e) {
            return "(约定文件读取失败,已跳过: " + e.getMessage() + ")";
        }
        if (!truncated) {
            return content.strip();
        }
        return dev.jclaudecode.tool.TruncateService.safeCut(content, MAX_FILE_CHARS).strip()
                + "\n…(约定过长已截断,全文请用 Read 工具按需读取: " + file + ")";
    }
}
