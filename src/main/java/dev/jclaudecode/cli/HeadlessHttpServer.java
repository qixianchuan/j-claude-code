package dev.jclaudecode.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 无头 HTTP SSE 服务(notes/329,学自 soloncode-ref run-headless-mode-http.md 的 /web/run 口径):
 * 把无头执行搬到 HTTP/SSE——POST /run 收 prompt,SSE 推 delta 事件流,以 result 事件收尾关闭。
 *
 * <p><b>安全边界先于功能</b>(参照的五条裁剪为单用户本机两条):
 * ① 只绑 127.0.0.1(开放外网是未来显式配置行为);
 * ② Bearer token 必须——取 JCC_HTTP_TOKEN,未设置则 {@link #start} 直接拒绝
 * (不提供无鉴权模式,与参照"无 token 一律 401"同口径)。
 *
 * <p><b>同内核</b>:执行由 {@link Executor} 接缝注入,生产路径复用 headless -p 同一
 * provider/loop 组装(不复制执行逻辑);测试注入假执行器全链路覆盖。
 * 执行在虚拟线程上跑,单请求串行(synchronized)——本机服务定位,防上下文交叉。</p>
 */
public final class HeadlessHttpServer {

    /** SSE 增量回调(可抛 IO:写流失败向上传播,由执行路径统一收尾)。 */
    @FunctionalInterface
    public interface DeltaCallback {
        void accept(String delta) throws IOException;
    }

    /** SSE 执行接缝:prompt → 逐段回调(text 段 / 终态)。 */
    @FunctionalInterface
    public interface Executor {
        /** @return 终态文本(写入 result 事件);异常时调用方包装 is_error result。 */
        String run(String prompt, DeltaCallback onDelta) throws Exception;
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final String token;
    private final Executor executor;
    /**
     * 执行串行锁:刻意与 {@code start}/{@code stop} 的 {@code this} 监视器分离 ——
     * 共用一把锁时,一个跑数分钟的 /run 会一直持有锁,使 {@link #stop()} 阻塞到执行结束,
     * "停止服务"变得不可控。两把锁各管一件事:this 管 server/pool 生命周期,execLock 管执行串行。
     */
    private final Object execLock = new Object();
    private final Object runMonitor = new Object();
    private HttpServer server;
    private ExecutorService pool;
    /** 停机中为 true：拒绝新的 /run，已有 /run 计入 activeRuns 供 stopGracefully 等待。 */
    private volatile boolean stopping;
    /** 已通过校验、尚未完成的 /run 数（由 runMonitor 保护）。 */
    private int activeRuns;

    public HeadlessHttpServer(String token, Executor executor) {
        this.token = token;
        this.executor = executor;
    }

    static void requireToken(String token) {
        if (token == null || token.isBlank()) {
            throw new IllegalStateException(
                    "HTTP 服务需要鉴权 token:设置环境变量 JCC_HTTP_TOKEN 后重试(不提供无鉴权模式)");
        }
    }

    /**
     * 启动(只绑 127.0.0.1)。
     *
     * @param port 监听端口(0 = 随机)
     * @return 实际端口
     * @throws IOException            端口占用等
     * @throws IllegalStateException  token 未配置(拒绝启动——不提供无鉴权模式)
     * @throws IllegalStateException  服务已启动(禁止重复 start —— 不经 stop 二次 start 会
     *                                覆盖字段,使旧 server 与旧线程池双双泄漏)
     */
    public synchronized int start(int port) throws IOException {
        requireToken(token);
        if (server != null) {
            throw new IllegalStateException("HTTP 服务已在运行(端口 " + server.getAddress().getPort() + "),先 stop() 再 start()");
        }
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        stopping = false;
        server.createContext("/health", this::handleHealth);
        server.createContext("/run", this::handleRun);
        // 虚拟线程池:每请求一线程;执行器内部自带串行守卫。
        // 提升为字段:HttpServer.stop(0) 不会关闭 setExecutor 传进来的 executor(JDK 约定由
        // 调用方收口),此前 pool 是局部变量、stop 里无从引用 → 反复 start/stop 会泄漏线程池。
        // 与 AgentLoop 并行池 R492"用完即关"保持同口径。
        pool = Executors.newVirtualThreadPerTaskExecutor();
        server.setExecutor(pool);
        server.start();
        return server.getAddress().getPort();
    }

    public synchronized void stop() {
        stopping = false;
        if (server != null) {
            server.stop(0);
            server = null;
        }
        if (pool != null) {
            // shutdownNow 且不 await:stop 的语义是"立刻收手"。池是虚拟线程的,中断在跑的
            // 请求是预期行为;若在此等待,stop 又会被长任务拖住,等于白分离 execLock。
            pool.shutdownNow();
            pool = null;
        }
    }

    /**
     * 优雅停机：先拒绝新的 /run，等待已在校验后开始的在途 /run 完成（最多 {@code graceMillis}），
     * 再执行 {@link #stop()} 立即收尾。用于 JVM shutdown hook（SIGINT/SIGTERM），让在途
     * {@code runOnce} 有机会把会话落盘；超时后仍强制中断并返回 {@code false}。
     *
     * @param graceMillis 最长等待毫秒数（<=0 表示不等待，等价于 stop）
     * @return true=所有在途请求都在宽限期内结束；false=超时（已继续强制停止）
     */
    public boolean stopGracefully(long graceMillis) {
        synchronized (this) {
            if (server == null && pool == null) {
                return true;
            }
            stopping = true;
        }
        boolean drained;
        long deadline = System.nanoTime() + Math.max(0L, graceMillis) * 1_000_000L;
        synchronized (runMonitor) {
            while (activeRuns > 0) {
                long remainingMs = (deadline - System.nanoTime()) / 1_000_000L;
                if (remainingMs <= 0) {
                    break;
                }
                try {
                    runMonitor.wait(remainingMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            drained = activeRuns == 0;
        }
        stop();
        return drained;
    }

    private boolean enterRun() {
        synchronized (runMonitor) {
            if (stopping) {
                return false;
            }
            activeRuns++;
            return true;
        }
    }

    private void exitRun() {
        synchronized (runMonitor) {
            if (activeRuns > 0) {
                activeRuns--;
            }
            if (activeRuns == 0) {
                runMonitor.notifyAll();
            }
        }
    }

    /** 探活(免鉴权:不含任何信息,只证明进程活着)。 */
    private void handleHealth(HttpExchange ex) throws IOException {
        byte[] body = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(200, body.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(body);
        }
    }

    private void handleRun(HttpExchange ex) throws IOException {
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            respond(ex, 405, "{\"error\":\"method not allowed\"}");
            return;
        }
        if (!authorized(ex)) {
            respond(ex, 401, "{\"error\":\"unauthorized\"}");
            return;
        }
        if (!enterRun()) {
            respond(ex, 503, "{\"error\":\"server stopping\"}");
            return;
        }
        try {
            handleRunInner(ex);
        } finally {
            exitRun();
        }
    }

    private void handleRunInner(HttpExchange ex) throws IOException {
        JsonNode body;
        try {
            // R504:请求体限量读 —— /run 只需要 prompt 与少量配置,1MB 绰绰有余;
            // 此前 readAllBytes 无上限,失控客户端或被利用的脚本可用巨包撑爆堆。
            // 第 8 批:字节级有界读取统一走 BoundedReads;本处保留「超限回 413」语义。
            dev.jclaudecode.net.BoundedReads.CappedBytes bounded =
                    dev.jclaudecode.net.BoundedReads.readAtMost(ex.getRequestBody(), MAX_BODY_BYTES);
            byte[] raw = bounded.capped() ? null : bounded.payload();
            if (raw == null) {
                respond(ex, 413, "{\"error\":\"body too large (limit 1MB)\"}");
                return;
            }
            body = MAPPER.readTree(raw);
        } catch (Exception e) {
            respond(ex, 400, "{\"error\":\"invalid json body\"}");
            return;
        }
        JsonNode promptNode = body == null ? null : body.get("prompt");
        String prompt = promptNode == null || promptNode.isNull() ? "" : promptNode.asText().strip();
        if (prompt.isEmpty()) {
            respond(ex, 400, "{\"error\":\"missing prompt\"}");
            return;
        }
        // SSE 响应头(text/event-stream;no-cache 兼容代理)
        ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.sendResponseHeaders(200, 0);
        OutputStream os = ex.getResponseBody();
        try (os) {
            String finalText;
            try {
                synchronized (execLock) { // 单请求串行:防同进程执行上下文交叉(本机服务定位)
                    finalText = executor.run(prompt,
                            delta -> sse(os, "{\"type\":\"delta\"," + "\"text\":" + jsonString(delta) + "}"));
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                finalText = null;
            } catch (Exception e) {
                // 执行结论(非请求故障):200 + is_error result(参照退出码映射口径)
                String msg = rootMessage(e);
                sse(os, "{\"type\":\"result\",\"text\":null,\"is_error\":true,"
                        + "\"error\":" + jsonString(msg) + "}");
                return;
            }
            sse(os, "{\"type\":\"result\",\"text\":" + jsonString(finalText)
                    + ",\"is_error\":false}");
        }
        // try-with-resources 关闭 body → 连接关闭(一次性执行:run 事件即终点)
    }

    /** R504:请求体软上限(1MB)。/run 的合法负载远小于此;超限按 413 拒绝。 */
    static final int MAX_BODY_BYTES = 1024 * 1024;

    // 第 8 批:原 private static readBounded(手写 8192 字节块循环)已删除。
    // 行为保持一致:恰好等于 1MB 仍是合法请求体;超过 1MB 时 capped() 为 true,
    // 调用方据此回 413。新原语用 max+1 探测字节判定,最多只多读 1 字节。

    private boolean authorized(HttpExchange ex) {
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        if (auth == null) {
            return false;
        }
        // R504:常量时间比较 —— String.equals 首个不同字符即短路,理论上可被计时侧信道
        // 逐字符逼近 token;MessageDigest.isEqual 对输入恒定耗时(只泄露长度差)。
        // 本机回环 + 长随机 token 下实际风险很低,但改造成本一行,防线取全。
        return java.security.MessageDigest.isEqual(
                auth.getBytes(StandardCharsets.UTF_8),
                ("Bearer " + token).getBytes(StandardCharsets.UTF_8));
    }

    /** 写一行 SSE 事件并冲刷(慢消费容忍:HTTP 本身即背压,不再额外处理)。 */
    private static void sse(OutputStream os, String json) throws IOException {
        os.write(("data: " + json + "\n\n").getBytes(StandardCharsets.UTF_8));
        os.flush();
    }

    private static void respond(HttpExchange ex, int status, String json) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(status, body.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(body);
        }
    }

    /**
     * 包内包装：null 要输出**不带引号的** JSON {@code null}（与 {@code Cli.jsonString} 把 null 变 `""` 不同）。
     *
     * <p>R544 收尾：转义本体已收到 {@code Cli.jsonEscape} 单一出口 —— 这里是全仓第三份口径的消灭点，
     * 不是新实现。
     */
    static String jsonString(String value) {
        if (value == null) {
            return "null";
        }
        return "\"" + Cli.jsonEscape(value) + "\"";
    }

    private static String rootMessage(Throwable e) {
        Throwable cur = e;
        while (cur.getCause() != null && cur.getCause() != cur) {
            cur = cur.getCause();
        }
        String msg = cur.getMessage();
        return msg == null || msg.isBlank() ? cur.getClass().getSimpleName() : msg;
    }
}
