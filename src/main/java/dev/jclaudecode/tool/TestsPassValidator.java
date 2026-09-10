package dev.jclaudecode.tool;

import java.io.IOException;
import java.nio.charset.Charset;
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
            Process process = new ProcessBuilder(shellPrefix(cmd))
                    .directory(dir.toFile())
                    .redirectErrorStream(true)
                    .start();
            String output;
            try (var in = process.getInputStream()) {
                output = new String(in.readAllBytes(), Charset.defaultCharset());
            }
            if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return new Runner.Result(-1, "验证命令超时(>" + TIMEOUT_SECONDS + "s)");
            }
            return new Runner.Result(process.exitValue(), tail(output));
        };
    }

    /** 平台 shell 前缀:Windows 用 cmd /c,其余用 sh -c。 */
    private static String[] shellPrefix(String cmd) {
        String os = System.getProperty("os.name", "");
        return os.toLowerCase().contains("win")
                ? new String[]{"cmd", "/c", cmd}
                : new String[]{"sh", "-c", cmd};
    }

    private static String tail(String output) {
        if (output == null || output.isBlank()) {
            return "";
        }
        String stripped = output.strip();
        return stripped.length() <= 500 ? stripped
                : "…" + stripped.substring(stripped.length() - 500);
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
