package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.concurrent.TimeUnit;

/**
 * Bash 工具(FR-10 / ADR-003):在项目目录执行命令,输出 stdout/stderr/退出码;
 * 默认超时 120s(上限 600s,超长命令请显式传 timeout;notes/29),输出上限 30k 字符
 * (截断并标注),不硬塞上下文(FR-17)。
 *
 * 执行说明:每命令独立进程(官方口径,notes/04 §3);env 不跨命令(每次新进程,天然满足);
 * 会话级 cd 状态由 loop 维护 ToolContext.cwd,本工具不感知。
 */
public final class BashTool implements Tool {

    public static final String NAME = "Bash";
    /** 默认超时:官方 BASH_DEFAULT_TIMEOUT_MS = 2 分钟(notes/29)。 */
    public static final long DEFAULT_TIMEOUT_MS = 120_000;
    /** 超时上限:官方 BASH_MAX_TIMEOUT_MS = 10 分钟(notes/29 D1);env 可覆盖。 */
    public static final long MAX_TIMEOUT_MS = 600_000;
    public static final long DEFAULT_MAX_OUTPUT_CHARS = 30_000;

    /** env 双界(notes/29 D2):覆盖默认与上限;上限 < 默认时以默认为准(官方语义)。 */
    static long defaultTimeoutMs() {
        return envLong("JCC_BASH_DEFAULT_TIMEOUT_MS", DEFAULT_TIMEOUT_MS);
    }

    static long maxTimeoutMs() {
        long max = envLong("JCC_BASH_MAX_TIMEOUT_MS", MAX_TIMEOUT_MS);
        long def = defaultTimeoutMs();
        return Math.max(max, def); // 有效上限 = max(MAX, DEFAULT)(notes/29 官方)
    }

    private static long envLong(String name, long fallback) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            long parsed = Long.parseLong(value.strip());
            return parsed > 0 ? parsed : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    @Override
    public ToolSpec spec() {
        ObjectNode properties = JsonNodeFactory.instance.objectNode();
        ObjectNode command = properties.putObject("command");
        command.put("type", "string");
        command.put("description", "要执行的 shell 命令。只读命令(ls/cat/grep/…)免确认;写操作会先征求同意。");
        ObjectNode timeout = properties.putObject("timeout");
        timeout.put("type", "integer");
        timeout.put("description", "超时(毫秒),默认 " + defaultTimeoutMs() + ",上限 " + maxTimeoutMs()
                + "(环境变量 JCC_BASH_DEFAULT_TIMEOUT_MS / JCC_BASH_MAX_TIMEOUT_MS 可覆盖;"
                + "长时间命令请显式传大值,如 300000)");
        ObjectNode description = properties.putObject("description");
        description.put("type", "string");
        description.put("description", "这条命令在做什么(给人看的说明)");

        ObjectNode parameters = JsonNodeFactory.instance.objectNode();
        parameters.put("type", "object");
        parameters.set("properties", properties);
        parameters.putArray("required").add("command");
        return new ToolSpec(NAME,
                "在 shell 中执行命令(工作目录:项目根)。输出包含 stdout/stderr 与退出码;超时或输出过大会被截断标注。",
                parameters, false, false);
    }

    @Override
    public ToolResult invoke(ToolContext ctx, JsonNode input)
            throws ToolException, IOException, InterruptedException {
        String command = input.path("command").asText("");
        if (command.isBlank()) {
            throw new ToolException("command 不能为空。");
        }
        // 生效超时 = min(requested(>0) ?: 默认, 上限);超上限被截断(notes/29 D1)
        long requested = input.path("timeout").isIntegralNumber() && input.path("timeout").asLong() > 0
                ? input.path("timeout").asLong()
                : defaultTimeoutMs();
        long timeoutMs = Math.min(requested, maxTimeoutMs());

        ProcessBuilder pb = ShellRunner.newProcess(command, ctx.cwd());
        pb.redirectErrorStream(false);
        Process process = pb.start();
        // 必须立刻关闭子进程 stdin:默认 Redirect.PIPE 时 Java 端持有写端且不关闭,
        // 任何读 stdin 的命令(cat / sort / python -i / read)都会阻塞到超时被杀
        // (审查 round 28 修复)。
        try {
            process.getOutputStream().close();
        } catch (IOException e) {
            // 子进程已退出时关闭 stdin 失败,无需处理
        }

        Charset charset = ShellRunner.outputCharset();
        StreamCapture out = new StreamCapture(process.getInputStream(), charset);
        StreamCapture err = new StreamCapture(process.getErrorStream(), charset);
        Thread outThread = new Thread(out, "bash-stdout");
        Thread errThread = new Thread(err, "bash-stderr");
        outThread.setDaemon(true);
        errThread.setDaemon(true);
        outThread.start();
        errThread.start();

        boolean finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
        boolean timedOut = false;
        if (!finished) {
            timedOut = true;
            // 清理加固(notes/29 D3):先温和 destroy,短暂等待,再强杀兜底
            process.destroy();
            if (!process.waitFor(2, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                process.waitFor(5, TimeUnit.SECONDS);
            }
        }
        outThread.join(2000);
        errThread.join(2000);

        // 强杀后进程仍可能存活(Windows 孙进程 / 被保护进程),此时 exitValue()
        // 抛 IllegalThreadStateException(未检查),会穿透 AgentLoop 炸掉整个回合。
        int exitCode = process.isAlive() ? -1 : process.exitValue();
        StringBuilder content = new StringBuilder();
        content.append("$ ").append(command).append('\n');
        if (!out.text.isEmpty()) {
            content.append("\n[stdout]\n").append(out.text);
            if (out.truncated) {
                content.append("\n[stdout 超长已截断]");
            }
        }
        if (!err.text.isEmpty()) {
            content.append("\n[stderr]\n").append(err.text);
            if (err.truncated) {
                content.append("\n[stderr 超长已截断]");
            }
        }
        content.append("\n[exit ").append(exitCode).append(']');
        if (timedOut) {
            // 含生效上限提示(notes/29 D5),便于模型下次调参
            content.append("\n[命令超过 ").append(timeoutMs).append("ms 未完成,已被终止;"
                    + "上限为 ").append(maxTimeoutMs()).append("ms,可传更大 timeout 重试]");
            if (process.isAlive()) {
                content.append("\n[警告] 进程未能终止,可能仍在后台运行");
            }
        }
        return ToolResult.of(TruncateService.truncate(content.toString(), 0).content());
    }

    /** 带字符上限的子进程输出捕获。 */
    private static final class StreamCapture implements Runnable {
        private final InputStream in;
        private final Charset charset;
        private final StringBuilder text = new StringBuilder();
        private boolean truncated;

        StreamCapture(InputStream in, Charset charset) {
            this.in = in;
            this.charset = charset;
        }

        @Override
        public void run() {
            try (in) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    if (text.length() >= DEFAULT_MAX_OUTPUT_CHARS) {
                        truncated = true;
                        // 继续排空输入,避免子进程因管道写满而阻塞
                        continue;
                    }
                    int room = (int) Math.min(read, DEFAULT_MAX_OUTPUT_CHARS - text.length());
                    text.append(new String(buffer, 0, room, charset));
                    if (read > room) {
                        truncated = true;
                    }
                }
            } catch (IOException ignored) {
                // 进程被杀时的读错误无需处理
            }
        }
    }
}
