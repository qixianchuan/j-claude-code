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
 * 默认超时 120s,输出上限 30k 字符(截断并标注),不硬塞上下文(FR-17)。
 *
 * 执行说明:每命令独立进程(官方口径,notes/04 §3);env 不跨命令(每次新进程,天然满足);
 * 会话级 cd 状态由 loop 维护 ToolContext.cwd,本工具不感知。
 */
public final class BashTool implements Tool {

    public static final String NAME = "Bash";
    public static final long DEFAULT_TIMEOUT_MS = 120_000;
    public static final long DEFAULT_MAX_OUTPUT_CHARS = 30_000;

    @Override
    public ToolSpec spec() {
        ObjectNode properties = JsonNodeFactory.instance.objectNode();
        ObjectNode command = properties.putObject("command");
        command.put("type", "string");
        command.put("description", "要执行的 shell 命令。只读命令(ls/cat/grep/…)免确认;写操作会先征求同意。");
        ObjectNode timeout = properties.putObject("timeout");
        timeout.put("type", "integer");
        timeout.put("description", "超时(毫秒),默认 120000");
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
        long timeoutMs = input.path("timeout").isIntegralNumber()
                ? input.path("timeout").asLong()
                : DEFAULT_TIMEOUT_MS;
        if (timeoutMs <= 0) {
            timeoutMs = DEFAULT_TIMEOUT_MS;
        }

        ProcessBuilder pb = ShellRunner.newProcess(command, ctx.cwd());
        pb.redirectErrorStream(false);
        Process process = pb.start();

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
            process.destroyForcibly();
            process.waitFor(5, TimeUnit.SECONDS);
        }
        outThread.join(2000);
        errThread.join(2000);

        int exitCode = process.exitValue();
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
            content.append("\n[命令超过 ").append(timeoutMs).append("ms,已被终止]");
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
