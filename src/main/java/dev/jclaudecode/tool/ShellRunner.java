package dev.jclaudecode.tool;

import java.nio.charset.Charset;
import java.nio.file.Path;
import java.util.List;

/**
 * 平台 shell 执行器(跨平台,NFR-1):POSIX 走 sh -lc,Windows 走 powershell。
 * v0.1 不解析命令结构;命令串交给平台 shell 解释(差异在 ADR-003 有记录)。
 */
public final class ShellRunner {

    private ShellRunner() {
    }

    public static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    /** 取子进程输出流的字符集:Windows 控制台代码页下用默认字符集,否则 UTF-8。 */
    public static Charset outputCharset() {
        if (isWindows()) {
            return Charset.defaultCharset();
        }
        return Charset.forName("UTF-8");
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
