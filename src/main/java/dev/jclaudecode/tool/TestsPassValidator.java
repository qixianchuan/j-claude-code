package dev.jclaudecode.tool;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/**
 * 命令式 Goal 验证器(notes/328,对应参照的 TestsPass 语义):跑一条验证命令
 * (如 {@code mvn test}),退出码 0 即通过,非 0 即失败(详情带输出尾部)。
 *
 * <p><b>命令来源受控</b>:生产路径命令只来自 {@code JCC_GOAL_VALIDATE_CMD} 环境变量
 * (用户显式配置),模型不可注入命令——验证器的输入只有 condition(展示用),
 * 防止模型借 complete 流程执行任意命令。未配置时由调用方回落 {@link GoalValidator#noop()}。</p>
 */
public final class TestsPassValidator implements GoalValidator {

    /** 验证命令执行超时(秒):验证是长操作,但不能无限等。 */
    static final int TIMEOUT_SECONDS = 300;

    /** 执行接缝:便于测试注入假 runner。 */
    @FunctionalInterface
    public interface Runner {
        Result run(String command, Path cwd) throws Exception;

        record Result(int exitCode, String outputTail) {
        }
    }

    private final String command;
    private final Path cwd;
    private final Runner runner;

    public TestsPassValidator(String command, Path cwd) {
        this(command, cwd, defaultRunner());
    }

    TestsPassValidator(String command, Path cwd, Runner runner) {
        this.command = command;
        this.cwd = cwd;
        this.runner = runner;
    }

    static Runner defaultRunner() {
        return (cmd, dir) -> {
            // R546(P2-9)：三处口径全部对齐 BashTool/ShellRunner ——
            // ① shell：旧写法用 `cmd /c`，而 Bash 工具走 PowerShell(-NoProfile -NonInteractive)：
            //    用户按 PowerShell 语法写的验证命令在 goal 里会挂（同一个仓库两套 shell）；
            // ② 字符集：旧写法用 Charset.defaultCharset()，中文 Windows 控制台实际按 OEM 代码页输出
            //    → 验证输出尾部乱码（ShellRunner.outputCharset 就是为此而存在）；
            // ③ 超时：旧写法只 destroyForcibly 直系，`cmd /c mvn test` 超时后 mvn/java 孙进程继续跑、
            //    继续往工作区写文件（R452/R462 在 BashTool 上修过的同一个坑）。
            Process process = ShellRunner.newProcess(cmd, dir)
                    .redirectErrorStream(true)
                    .start();
            // R508(审查 §3.6):必须关掉子进程 stdin。命令若读 stdin(如 `cat`、交互式 CLI)
            // 会一直等,而下面的读取与 waitFor 都会因此挂死 —— 300s 超时永远不触发。
            // 与 BashTool 同一取舍。
            try {
                process.getOutputStream().close();
            } catch (IOException ignored) {
                // 关不上不致命:下面的独立抽干线程 + 超时仍能兜底
            }
            // 在独立线程抽干输出:管道缓冲写满会阻塞子进程 → 进程不退出 → waitFor 等不到;
            // 顺带把"输出无上限堆内存"变成有界读取(最终只保留尾部)。
            StringBuilder output = new StringBuilder();
            Thread drain = new Thread(() -> {
                try (var in = process.getInputStream()) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) >= 0) {
                        synchronized (output) {
                            output.append(new String(buf, 0, n, ShellRunner.outputCharset()));
                        }
                    }
                } catch (IOException ignored) {
                    // 读失败:输出可能不完整,退出码/超时仍可判定
                }
            }, "goal-validate-drain");
            drain.setDaemon(true);
            drain.start();
            if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                // 超时：杀整棵树（含 mvn/java 孙进程），不能只杀直系 shell
                dev.jclaudecode.ProcessTree.killTree(process);
                drain.interrupt();
                return new Runner.Result(-1, "验证命令超时(>" + TIMEOUT_SECONDS + "s)");
            }
            // 进程已退出:等抽干线程收尾(短超时,防孙进程仍持有 stdout 时无限等)
            try {
                drain.join(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            String text;
            synchronized (output) {
                text = output.toString();
            }
            return new Runner.Result(process.exitValue(), tail(text));
        };
    }

    private static String tail(String output) {
        if (output == null || output.isBlank()) {
            return "";
        }
        String stripped = output.strip();
        return stripped.length() <= 500 ? stripped
                // R546：走 safeTail —— 旧的 substring(len-500) 会把代理对切在开头，
                // 留下半个低位代理（与 B 批 safeCut 同一个病根、不同方向），被纪律扫描抓个现行。
                : "…" + TruncateService.safeTail(stripped, 500);
    }

    @Override
    public ValidationResult validate(String condition) {
        try {
            Runner.Result result = runner.run(command, cwd);
            if (result.exitCode() == 0) {
                return ValidationResult.pass();
            }
            return ValidationResult.fail("验证命令 '" + command + "' 退出码 " + result.exitCode()
                    + (result.outputTail().isEmpty() ? "" : "\n输出尾部:\n" + result.outputTail()));
        } catch (IOException e) {
            return ValidationResult.fail("验证命令无法启动: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ValidationResult.fail("验证命令被中断");
        } catch (Exception e) {
            return ValidationResult.fail("验证命令异常: " + e.getMessage());
        }
    }
}
