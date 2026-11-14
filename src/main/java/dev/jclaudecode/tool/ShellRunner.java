package dev.jclaudecode.tool;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * 平台 shell 执行器(跨平台,NFR-1):POSIX 走 sh -lc,Windows 走 powershell。
 * v0.1 不解析命令结构;命令串交给平台 shell 解释(差异在 ADR-003 有记录)。
 *
 * 为什么交给平台 shell 而不是自己分词执行:官方语义要求支持 {@code cd x && 命令}、
 * 管道、重定向这类 shell 语法;自己实现分词等于重写一个 shell。代价是 Windows 与
 * POSIX 的可用性差异(POSIX 选项在 PowerShell 下不认识)只能靠提示词与文档约束。
 *
 * 协作:{@link BashTool} 是唯一使用者:它负责进程生命周期,本类只负责"怎么把命令
 * 交给系统"和"用什么字符集解读输出"。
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
     *
     * @return 当前是否为 Windows 平台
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
     *
     * @return 解读子进程输出应使用的字符集;非 Windows 恒为 UTF-8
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

    /**
     * 构造"执行一段命令串"的进程命令行。
     *
     * <p>参数不能少:
     * - {@code -NoProfile}:不加载用户 profile,否则每个命令都要多花几百毫秒,
     *   且 profile 里可能打印横幅污染输出;
     * - {@code -NonInteractive}:禁止 PowerShell 在需要输入时弹出等待提示;
     * - {@code sh -lc}(而非 {@code -c}):login shell 才会加载 /etc/profile 与
     *   ~/.profile,让 {@code node} / {@code mvn} 等装在用户目录下的命令可解析。
     *   <b>安全含义(挂账 7.2,记录在案)</b>:这等于让每条命令/hook 继承用户 profile 的
     *   全部副作用(alias、函数覆盖、环境变量、乃至可执行代码),与 Windows 侧
     *   {@code -NoProfile} 的口径正好相反;也是 7.1 里"白名单命令被别名改写"的放大器。
     *   改成 {@code -c} 会让装在用户目录的命令解析不到,属产品取舍,本轮只写明前提。
     *
     * @param command 待执行的命令串
     * @return 进程命令行(argv 列表,不经过二次分词)
     */
    public static List<String> commandLine(String command) {
        if (isWindows()) {
            return List.of("powershell", "-NoProfile", "-NonInteractive", "-Command", command);
        }
        return List.of("sh", "-lc", command);
    }

    /**
     * 构造以 {@code cwd} 为工作目录、执行 {@code command} 的进程构造器。
     *
     * <p>注意:返回的构造器默认把 stdin 设为 PIPE,调用方必须在 {@code start()} 后
     * 立刻关闭 {@code getOutputStream()},否则读 stdin 的子进程会一直阻塞。
     *
     * @param command 命令串
     * @param cwd     子进程工作目录
     * @return 尚未启动的 {@link ProcessBuilder}
     */
    public static ProcessBuilder newProcess(String command, Path cwd) {
        ProcessBuilder pb = new ProcessBuilder(commandLine(command));
        pb.directory(cwd.toFile());
        return pb;
    }
}
