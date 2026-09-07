package dev.jclaudecode.tool;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * 平台 shell 执行器(跨平台,NFR-1):POSIX 走 sh -lc,Windows 走 powershell。
 * v0.1 不解析命令结构;命令串交给平台 shell 解释(差异在 ADR-003 有记录)。
 */
public final class ShellRunner {

    private ShellRunner() {
    }

    /**
     * 是否 Windows 平台。
     *
     * <p>{@code toLowerCase} 必须指定 {@link Locale#ROOT}:在土耳其语区
     * {@code "WINDOWS".toLowerCase()} 得到 {@code "wındows"}(无点 i),不含 "win",
     * 会误判为非 Windows(阿里巴巴 Java 开发手册:避免 Locale 相关的隐式行为)。
     */
    public static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    /**
     * 取子进程输出流的字符集。
     *
     * <p>JDK 18+(JEP 400)起 {@code file.encoding} 恒为 UTF-8,但中文 Windows 控制台
     * 子进程实际按 OEM 代码页(GBK)输出。故 Windows 上取 JDK 的
     * {@code native.encoding} 而非 {@link Charset#defaultCharset()},避免中文输出乱码。
     */
    public static Charset outputCharset() {
        if (isWindows()) {
            String nativeEncoding = System.getProperty("native.encoding");
            if (nativeEncoding != null && !nativeEncoding.isBlank()) {
                try {
                    return Charset.forName(nativeEncoding);
                } catch (IllegalArgumentException e) {
                    // 未知编码名 → 回退到默认字符集
                    return Charset.defaultCharset();
                }
            }
            return Charset.defaultCharset();
        }
        return StandardCharsets.UTF_8;
    }

    /** 构造"执行一段命令串"的进程命令行。 */
    public static List<String> commandLine(String command) {
        if (isWindows()) {
            return List.of("powershell", "-NoProfile", "-NonInteractive", "-Command", command);
        }
        return List.of("sh", "-lc", command);
    }

    public static ProcessBuilder newProcess(String command, Path cwd) {
        ProcessBuilder pb = new ProcessBuilder(commandLine(command));
        pb.directory(cwd.toFile());
        return pb;
    }
}
