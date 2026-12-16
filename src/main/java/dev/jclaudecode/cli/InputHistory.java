package dev.jclaudecode.cli;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayDeque;
import java.util.List;

/**
 * REPL 输入历史(notes/281 G50,round 344):交互输入逐条追加到 ~/.jcc/history,
 * 供 {@code /history} 回看最近记录。fail-soft:历史读写失败不影响主流程
 * (历史是便利品,不是关键路径);{@link #disabled()} 实例(headless/测试/12 参
 * 旧签名)为零操作。
 *
 * <p>设计取舍:采用"持久化 + /history 命令"而非 jline ConsoleReader——pom 仅有
 * jline-terminal(无 jline-reader),新增依赖违背零成本原则;且 runRepl 的
 * BufferedReader 注入测试面(CliReplTest 多处 StringReader)保持不变。
 *
 * <p><b>第 15 批(OPEN-ITEMS §2.24)</b>——补上 3 个长期挂账的资源/安全缺口:
 * <ul>
 *   <li><b>永不轮转</b>(09-13 报告 2.37 / 11-01 复审 §5.5):{@link #append} 前若当前文件
 *       超过软上限 {@link #DEFAULT_MAX_HISTORY_BYTES}(系统属性 {@code jcc.history.maxBytes}
 *       可覆盖),改名为 {@code history.1}(REPLACE_EXISTING,只保留一代;磁盘占用上限
 *       ≈ 2×阈值),与审计日志 {@code PermissionGate.rotateAuditIfNeeded} 同一口径;
 *       轮转失败不丢历史,继续追加、下次再试。</li>
 *   <li><b>{@code /history} 整读整文件</b>:{@link #recent(int)} 由 {@code Files.readAllLines}
 *       (全量物化进堆)改为流式逐行 + 只保留末尾 {@code n} 条(内存 O(n) 条,与文件大小无关)。</li>
 *   <li><b>不净化</b>:{@code /history} 会把历史原样打到终端,旧实现把粘贴进来的 ESC/控制字符
 *       原样落盘并原样回显。现 {@link #append} 与 {@link #recent} 都经 {@link #sanitize}:
 *       先 {@code Tui.stripAnsi} 剥 CSI 色码、再把其余 ISO 控制字符(含 ESC/换行/BEL)折叠为
 *       空格并 strip;对旧历史文件同样生效(读时再净化一次)。</li>
 *   <li><b>权限</b>(09-13 报告 2.37):历史可能含粘贴的密钥;POSIX 上首次创建即以
 *       {@code rw-------}(0600)建文件,对已存在文件也收紧到 0600;非 POSIX 平台无权限位
 *       可设,静默跳过。</li>
 * </ul>
 */
public final class InputHistory {

    /** /history 默认展示条数。 */
    public static final int DEFAULT_RECENT = 20;

    /**
     * 历史文件软上限(字节,默认 512 KiB):超过后在下一次 {@link #append} 前把当前文件轮转为
     * {@code history.1}(只保留一代;磁盘占用上限 ≈ 2×阈值)。
     */
    static final long DEFAULT_MAX_HISTORY_BYTES = 512L * 1024;

    /** 轮转阈值的系统属性接缝名(测试/脚本在 JVM 内注入小阈值)。 */
    static final String MAX_BYTES_PROPERTY = "jcc.history.maxBytes";

    private final Path file;

    /** public(round 348,G51):TUI 包跨包注入(tui 包不落 cli 包私有面);测试注入临时文件。 */
    public InputHistory(Path file) {
        this.file = file;
    }

    /** 默认历史文件:~/.jcc/history。 */
    public static InputHistory defaultHistory() {
        return new InputHistory(dev.jclaudecode.JccPaths.globalHistoryFile());
    }

    /** 零操作实例:headless/测试路径(12 参 runRepl 旧签名)不落任何文件。 */
    public static InputHistory disabled() {
        return new InputHistory(null);
    }

    /**
     * 追加一条输入;目录不存在自动创建,任何 IO 失败静默跳过。
     *
     * <p>写入前:超过软上限先轮转到 {@code history.1};POSIX 上把文件收紧为 {@code rw-------};
     * 写入内容经 {@link #sanitize} 净化(剥 ANSI / 折叠控制字符)。
     */
    public synchronized void append(String line) {
        if (file == null || line == null || line.isBlank()) {
            return;
        }
        String cleaned = sanitize(line);
        if (cleaned.isEmpty()) {
            return;
        }
        try {
            Files.createDirectories(file.getParent());
            rotateIfNeeded(file);
            ensureOwnerOnlyQuietly(file);
            Files.writeString(file, cleaned + System.lineSeparator(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
            // 历史是便利品:写失败不影响对话主流程
        }
    }

    /**
     * 最近 {@code n} 条记录(时间正序);文件不存在或读失败返回空列表。
     *
     * <p>流式逐行读取并只保留末尾 {@code n} 条(不整读全文件进堆);读出的行经
     * {@link #sanitize} 净化,旧历史文件里的 ESC/控制字符不会回显到终端。
     *
     * @param n 最多返回条数;n&lt;=0 返回空
     * @return 最多 n 条的历史行
     */
    public synchronized List<String> recent(int n) {
        if (file == null || n <= 0) {
            return List.of();
        }
        try {
            if (!Files.isRegularFile(file)) {
                return List.of();
            }
            ArrayDeque<String> tail = new ArrayDeque<>(Math.min(Math.max(n, 1), 256));
            try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (tail.size() == n) {
                        tail.removeFirst();
                    }
                    tail.addLast(sanitize(line));
                }
            }
            return List.copyOf(tail);
        } catch (IOException e) {
            return List.of();
        }
    }

    /** 轮转阈值:系统属性 {@code jcc.history.maxBytes} 优先(非法/非正值静默回退默认)。 */
    static long maxHistoryBytes() {
        String prop = System.getProperty(MAX_BYTES_PROPERTY);
        if (prop != null && !prop.isBlank()) {
            try {
                long v = Long.parseLong(prop.strip());
                if (v > 0) {
                    return v;
                }
            } catch (NumberFormatException ignored) {
                // 非法值回退默认(与 jcc.audit.maxBytes 同口径)
            }
        }
        return DEFAULT_MAX_HISTORY_BYTES;
    }

    /** 超软上限时把当前历史改名为 {@code history.1}(只保留一代);失败不抛、不丢历史。 */
    private static void rotateIfNeeded(Path file) {
        try {
            if (!Files.isRegularFile(file) || Files.size(file) <= maxHistoryBytes()) {
                return;
            }
            Path rotated = file.resolveSibling(file.getFileName() + ".1");
            Files.move(file, rotated, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) {
            // 轮转失败(Windows 上被并发打开等)不丢历史:放弃本轮轮转继续追加,下次再试
        }
    }

    /**
     * POSIX 上把历史文件收紧为 {@code rw-------}(首次创建即以 0600 建,避免 umask 644 窗口);
     * 非 POSIX 文件系统(Windows)没有权限位可设,静默跳过。失败不阻断追加。
     */
    private static void ensureOwnerOnlyQuietly(Path file) {
        try {
            if (!Files.exists(file)) {
                try {
                    Files.createFile(file, PosixFilePermissions.asFileAttribute(
                            PosixFilePermissions.fromString("rw-------")));
                } catch (UnsupportedOperationException windows) {
                    Files.createFile(file); // Windows:沿用默认 ACL
                } catch (FileAlreadyExistsException race) {
                    // 另一实例刚建好:落到下面统一收紧
                }
            }
            try {
                Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
            } catch (UnsupportedOperationException windows) {
                // 无 POSIX 权限视图:跳过
            }
        } catch (IOException ignored) {
            // 权限收紧失败不阻断写入(历史是便利品)
        }
    }

    /**
     * 净化一条历史文本:先剥 ANSI CSI 序列(复用 {@code Tui.stripAnsi} 单一出口),再把其余
     * ISO 控制字符(ESC/换行/制表/BEL 等)折叠为单个空格并 strip。
     *
     * @param line 原始历史行;{@code null} 视为空串
     * @return 可安全回显到终端的单行文本
     */
    static String sanitize(String line) {
        if (line == null) {
            return "";
        }
        String noAnsi = dev.jclaudecode.tui.Tui.stripAnsi(line);
        StringBuilder sb = new StringBuilder(noAnsi.length());
        boolean pendingSpace = false;
        for (int i = 0; i < noAnsi.length(); i++) {
            char c = noAnsi.charAt(i);
            if (Character.isISOControl(c)) {
                pendingSpace = true;
                continue;
            }
            if (pendingSpace) {
                sb.append(' ');
                pendingSpace = false;
            }
            sb.append(c);
        }
        return sb.toString().strip();
    }
}