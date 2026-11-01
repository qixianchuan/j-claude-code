package dev.jclaudecode.mcp;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link Transports} 分派与异常契约测试(ADR-009,审查 P2-8:该类此前 0 覆盖)。
 *
 * <p>为什么值得测:这个工厂是所有 MCP 连接的唯一入口,却只有 {@code switch} 一个分支 +
 * 一条 url 校验——"没什么逻辑"恰恰意味着没人看它,分派写反或校验被删都不会有任何
 * 测试报警。三个断言分别钉住:两个 kind 各走对分支、两类 url 缺陷各自的异常类型。
 */
class TransportsTest {

    /** 当前 JVM 的 java 可执行文件(Windows 为 java.exe)。 */
    private static String javaBin() {
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        return Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java").toString();
    }

    /**
     * STDIO kind 必须产出 {@link StdioTransport}。
     *
     * <p>用 {@code java -version} 作子进程:秒退的短命进程,不留悬挂进程。
     * <b>刻意不用不存在的命令</b> —— 那样拿到的是 {@code IOException},
     * 只能证明"启动会失败",证明不了分派走的是哪条分支。
     */
    @Test
    void stdioKindYieldsStdioTransport() throws Exception {
        Transport transport = Transports.forServer(
                McpConfig.Server.stdio("local", List.of(javaBin(), "-version")));
        try {
            assertTrue(transport instanceof StdioTransport,
                    "STDIO kind 应产出 StdioTransport,实际: " + transport.getClass().getName());
            assertFalse(transport instanceof HttpTransport, "STDIO kind 不应产出 HttpTransport");
        } finally {
            transport.close();
        }
    }

    /**
     * HTTP kind 且 url 为 null / 空白 → {@link IOException}(受检异常,调用方必须处理)。
     *
     * <p>这是本类<b>唯一</b>显式校验的分支:配置里写了 {@code "url": ""} 或漏写 url 时,
     * 必须得到可捕获的 {@code IOException},而不是把 null 传进 {@code URI.create}
     * 撞出 {@code NullPointerException} 一路炸到 CLI 顶层。
     */
    @Test
    void httpWithBlankUrlThrowsIOException() {
        assertThrows(IOException.class,
                () -> Transports.forServer(McpConfig.Server.http("remote", "", Map.of())),
                "空串 url 应抛 IOException");
        assertThrows(IOException.class,
                () -> Transports.forServer(McpConfig.Server.http("remote", "   ", Map.of())),
                "纯空白 url 应抛 IOException");
        assertThrows(IOException.class,
                () -> Transports.forServer(McpConfig.Server.http("remote", null, Map.of())),
                "null url 应抛 IOException");
    }

    /**
     * HTTP kind 且 url 非空但格式非法 → <b>未检查</b>的 {@link IllegalArgumentException}。
     *
     * <p><b>本用例记录的是既有契约,不是赞同它。</b>{@link Transports#forServer} 的 javadoc
     * 自陈"已知偏差":方法只声明 {@code throws IOException},但此时抛出的
     * {@link IllegalArgumentException} 来自 {@link HttpTransport} 构造里的
     * {@code java.net.URI#create},属于未检查异常,<b>不会被 {@code throws IOException} 覆盖</b>,
     * 会直接穿透本方法。调用方若要兜底必须自行捕获 {@link RuntimeException}。
     *
     * <p>钉住它的理由:这是一条<b>对外可见的行为</b>(调用方的 catch 块要按它写),
     * 若将来有人把非法 url 收敛成 {@code IOException} 或返回降级实现,本断言会红,
     * 提醒同步修改文档与所有调用点 —— 而不是让契约在无人知晓处漂移。
     */
    @Test
    void httpWithMalformedUrlThrowsIllegalArgumentException() {
        assertThrows(IllegalArgumentException.class,
                () -> Transports.forServer(McpConfig.Server.http("remote", "http://", Map.of())),
                "缺少 authority 的 url 应抛 IllegalArgumentException(穿透 throws IOException)");
        assertThrows(IllegalArgumentException.class,
                () -> Transports.forServer(McpConfig.Server.http("remote", "ht tp://example.com/mcp", Map.of())),
                "含空格的 url 应抛 IllegalArgumentException(穿透 throws IOException)");
    }
}
