package dev.jclaudecode.tool;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * 长期记忆存储(notes/326,学自 soloncode-ref MemoryProvider 的双作用域 Markdown 模型):
 * 全局 {@code ~/.jclaudecode/MEMORY.md} + 项目 {@code .jclaudecode/MEMORY.md}。
 *
 * <p>Markdown 即存储——记忆是人可读可改的文本文件,无索引无数据库;
 * 追加式语义(append 一行一条),整理交给模型(自定义命令承载)。</p>
 */
public final class MemoryStore {

    /**
     * 记忆注入上限的**字符**数（不是字节）。
     *
     * <p>R542(P3-2)：旧名 INJECT_MAX_BYTES 与实际口径不符（比的是 {@code content.length()}），
     * 名字骗人比量小更坑：CJK 记忆按字节算只有名义值的 1/3，按字符算则接近 3 倍体量。
     * 取“名字跟实现”这个方向改名，预算语义（2000 个字符）不变。
     */
    public static final int INJECT_MAX_CHARS = 2000;

    private MemoryStore() {
    }

    /**
     * 记忆文件路径:scope=global → {@code <JCC_HOME|user.home>/.jclaudecode/MEMORY.md};
     * project → {@code <cwd>/.jclaudecode/MEMORY.md}(路径口径见 notes/379)。
     */
    public static Path fileFor(String scope, Path cwd) {
        if ("global".equals(scope)) {
            return dev.jclaudecode.JccPaths.globalAssetDir().resolve("MEMORY.md");
        }
        return dev.jclaudecode.JccPaths.projectAssetDir(cwd).resolve("MEMORY.md");
    }

    /** 读取记忆全文;文件不存在返回 null。IO 失败同样返回 null(记忆不可用不致命)。 */
    public static String read(Path file) {
        try {
            if (!Files.isRegularFile(file)) {
                return null;
            }
            String content = Files.readString(file, StandardCharsets.UTF_8);
            return content.isBlank() ? null : content;
        } catch (IOException e) {
            return null;
        }
    }

    /** 追加一条记忆(自动补换行);目录不存在自动创建。 */
    public static void append(Path file, String entry) throws IOException {
        Files.createDirectories(file.getParent());
        String line = entry.endsWith("\n") ? entry : entry + "\n";
        Files.writeString(file, line, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    /**
     * 生成注入系统提示词的记忆段:两个作用域的现有内容,超上限截尾;
     * 两条记忆都为空时返回 null(不注入)。
     */
    public static String memorySection(Path cwd) {
        StringBuilder sb = new StringBuilder();
        String global = read(fileFor("global", cwd));
        if (global != null) {
            sb.append("### 用户全局记忆(~/.jclaudecode/MEMORY.md)\n")
                    .append(truncate(global)).append('\n');
        }
        String project = read(fileFor("project", cwd));
        if (project != null) {
            sb.append("### 项目记忆(.jclaudecode/MEMORY.md)\n")
                    .append(truncate(project)).append('\n');
        }
        if (sb.isEmpty()) {
            return null;
        }
        return "## 长期记忆\n\n以下是此前会话沉淀的记忆,与当前任务相关时遵循;\n"
                + "可用 memory 工具读取全文或追加新记忆:\n\n" + sb.toString().strip();
    }

    private static String truncate(String content) {
        if (content.length() <= INJECT_MAX_CHARS) {
            return content.strip();
        }
        // R542(P2-4/P3-2)：走安全截断，不拆代理对
        return TruncateService.safeCut(content, INJECT_MAX_CHARS).strip()
                + "\n(记忆过长已截断,全文可用 memory 工具读取)";
    }
}
