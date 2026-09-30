package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import dev.jclaudecode.testing.TestHttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * 网页工具的流内空闲看门狗(审查批次 2 严重 1 回归)。
 *
 * <p>缺陷:{@code .timeout(responseMillis)} 只保护到<b>响应头</b>。而
 * {@code BodyHandlers.ofInputStream()} 在收到头时就返回,之后正文再无任何超时能救。
 * 字节上限(MAX_BODY_BYTES / MAX_RESPONSE_BYTES)只封顶<b>体积</b>不封顶<b>时间</b>,
 * 所以服务端发完 200 头再以极慢速度滴字节,既不超上限也不触发超时,工具永久挂住、
 * 整个回合被拖死。{@code IdleGuard}(notes/335)本就是为此而生,原先只接在两个
 * provider 的 SSE 上,WebFetch / WebSearch 漏了。
 *
 * <p>本测试起一个"发完头就再也不写"的本地服务,把 {@code jcc.api.idle.timeout.ms}
 * 压到 800ms,断言工具<b>抛错而不是挂住</b>。
 *
 * <p>接缝说明:{@code Timeouts.idleMillis()} 原先只读环境变量,JVM 内改不了 ——
 * 那样只能真等 120 秒。已按同文件 {@code stdioMillis()} 的既有做法加上系统属性
 * {@code jcc.api.idle.timeout.ms} 优先(该处的注释已写明同样理由)。
 */
@ResourceLock(Resources.SYSTEM_PROPERTIES)
class WebToolIdleGuardTest {

    private TestHttpServer server;
    private String base;
    private String previousProp;
    private String previousAllowPrivate;
    private final CountDownLatch stalled = new CountDownLatch(1);
    /** tearDown 里释放,让"假装卡住"的服务端线程立刻退出 —— 不能用 sleep 硬等 60 秒。 */
    private final CountDownLatch releaseHandler = new CountDownLatch(1);

    @BeforeEach
    void setUp() throws Exception {
        previousProp = System.getProperty("jcc.api.idle.timeout.ms");
        System.setProperty("jcc.api.idle.timeout.ms", "800");
        // SSRF 护栏默认拒绝环回/私网地址(见 WebFetchTool),本例要连本地测试服,
        // 故走该护栏自带的显式放行开关 —— 与既有 WebFetchToolTest 同口径。
        previousAllowPrivate = System.getProperty("jcc.webfetch.allowPrivate");
        System.setProperty("jcc.webfetch.allowPrivate", "1");

        server = TestHttpServer.start();
        // 发完 200 响应头就 flush,然后**永不**再写任何字节 —— 模拟卡住的服务端。
        // 这里必须用自定义 handler(不能用 text(...)):要的是"只写一半就停住"的
        // 分块流,正好属于 TestHttpServer Javadoc 里说的"需手动控流"场景。
        server.context("/stall", exchange -> {
            exchange.sendResponseHeaders(200, 0); // 0 = 无 Content-Length,分块到不了就卡住
            try (OutputStream os = exchange.getResponseBody()) {
                os.write("partial".getBytes(StandardCharsets.UTF_8));
                os.flush();
                stalled.countDown();
                // 不再写,也不 close,直到客户端断开(看门狗)或 tearDown 放行
                releaseHandler.await(60, TimeUnit.SECONDS);
            } catch (InterruptedException | IOException ignored) {
                // 客户端(看门狗)关流后会走到这里,属预期
            } finally {
                exchange.close();
            }
        });
        base = server.base();
    }

    @AfterEach
    void tearDown() {
        if (previousProp == null) {
            System.clearProperty("jcc.api.idle.timeout.ms");
        } else {
            System.setProperty("jcc.api.idle.timeout.ms", previousProp);
        }
        if (previousAllowPrivate == null) {
            System.clearProperty("jcc.webfetch.allowPrivate");
        } else {
            System.setProperty("jcc.webfetch.allowPrivate", previousAllowPrivate);
        }
        if (server != null) {
            releaseHandler.countDown(); // 先放行卡住的服务端线程,否则它会拖住 JVM 退出
            server.close();
        }
    }

    @Test
    void webFetchFailsInsteadOfHangingWhenServerStallsAfterHeaders() throws Exception {
        WebFetchTool tool = new WebFetchTool();
        var input = JsonNodeFactory.instance.objectNode().put("url", base + "/stall");

        long start = System.nanoTime();
        ToolException e = assertThrows(ToolException.class, () -> tool.invoke(
                        new ToolContext(java.nio.file.Path.of(System.getProperty("java.io.tmpdir"))),
                        input),
                "服务端发完响应头后停住时,WebFetch 必须报空闲超时,而不是永久挂住");
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;

        assertTrue(e.getMessage().contains("未收到新数据"),
                "错误文案应指出是流内空闲超时,便于用户判断是源站问题,实际:" + e.getMessage());
        assertTrue(elapsedMs < 30_000,
                "应在看门狗超时附近快速失败(实际耗时 " + elapsedMs + "ms);若接近 60s 说明未接看门狗");
        assertTrue(stalled.getCount() == 0, "前置:服务端应已发头并停住");
    }
}
