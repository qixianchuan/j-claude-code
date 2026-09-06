package dev.jclaudecode.mcp;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * stdio 传输(notes/15 §3):子进程 stdin=请求、stdout=响应、stderr 透传终端。
 * 关闭时先 destroy,3s 不退出再强杀。
 */
public final class StdioTransport implements Transport {

    private final Process process;
    private final BufferedWriter writer;
    private final BufferedReader reader;

    public StdioTransport(List<String> command) throws IOException {
        // 服务端日志透传到用户终端,便于诊断(ADR-006)
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.redirectError(ProcessBuilder.Redirect.INHERIT);
        this.process = builder.start();
        this.writer = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
        this.reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
    }

    @Override
    public synchronized void send(String jsonLine) throws IOException {
        writer.write(jsonLine);
        writer.newLine();
        writer.flush();
    }

    @Override
    public String receiveLine() throws IOException {
        String line = reader.readLine();
        if (line == null) {
            throw new IOException("MCP 服务端进程已退出(stdout 关闭)");
        }
        return line;
    }

    @Override
    public void close() throws IOException {
        try {
            writer.close();
        } catch (IOException ignored) {
            // 已经断开则忽略
        }
        process.destroy();
        try {
            if (!process.waitFor(3, TimeUnit.SECONDS)) {
                process.destroyForcibly();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
        reader.close();
    }
}