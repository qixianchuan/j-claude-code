package dev.jclaudecode.mcp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 8 批 · C 路候选 4:推送洪泛时 {@code McpClient.drainPush()} 必须有界返回。
 *
 * <p><b>缺陷</b>:{@code drainPush()} 的 {@code while ((data = pollPush()) != null)} 没有消费
 * 上限。GET 守护线程持续用 {@code put} 填 256 槽的推送队列,若 server 推送快于消费,
 * {@code pollPush()} 永远非 null → 三个同步 RPC 入口({@code callTool / readResource /
 * getPrompt})全部卡在推送消费里,工具调用永不返回。
 * 既有 {@code McpPushConsumeTest.drainPushConsumesBeforeRpc} 只放 2 条有限推送,
 * {@code backpressureKeepsSequenceAndNoOom} 测的是直接慢取 {@code pollPush},都没覆盖
 * 「无限供给 + drainPush」。
 *
 * <p><b>先红后绿</b>:HEAD 下 2s 内不返回(红);给单次消费加 256 预算后立即返回(绿)。
 * 供给端用 {@code stop} 标志在 finally 里收口,避免留下失控线程污染后续测试。
 *
 * <p>全程重定向 {@code System.err}:每条推送都会打一行诊断,洪泛用例会有数百行输出。
 * 用 {@code @ResourceLock(Resources.SYSTEM_ERR)} 与并行测试互斥。
 */
@ResourceLock(Resources.SYSTEM_ERR)
class McpClientDrainPushBudgetTest {

    private static final String INIT_RESP =
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-03-26\","
                    + "\"capabilities\":{},\"serverInfo\":{\"name\":\"fake\",\"version\":\"1.0\"}}}";
    private static final String TOOLS_RESP =
            "{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[]}}";
    private static final String PUSH =
            "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/updated\",\"params\":{}}";

    /** 只实现握手需要的两条响应;推送由 supplier 决定(可为无限流)。 */
    private static final class PushTransport implements Transport {
        private final ArrayDeque<String> responses =
                new ArrayDeque<>(List.of(INIT_RESP, TOOLS_RESP));
        private final Supplier<String> pushes;

        PushTransport(Supplier<String> pushes) {
            this.pushes = pushes;
        }

        @Override
        public void send(String jsonLine) {
        }

        @Override
        public String receiveLine() {
            return responses.pollFirst();
        }

        @Override
        public void close() {
        }

        @Override
        public String pollPush() {
            return pushes.get();
        }
    }

    /** 把诊断输出静音,返回原来的 System.err 供 finally 恢复。 */
    private static PrintStream silenceErr() {
        PrintStream original = System.err;
        System.setErr(new PrintStream(OutputStream.nullOutputStream(), true, StandardCharsets.UTF_8));
        return original;
    }

    @Test
    void drainPushReturnsBoundedlyUnderUnboundedPushFlood() throws Exception {
        AtomicBoolean stop = new AtomicBoolean(false);
        AtomicInteger delivered = new AtomicInteger();
        McpClient client = McpClient.connect(new PushTransport(() -> {
            if (stop.get()) {
                return null;
            }
            delivered.incrementAndGet();
            return PUSH;
        }), "test");

        PrintStream original = silenceErr();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        Future<?> future = pool.submit(client::drainPush);
        try {
            // HEAD:无上界 while → 2s 内不返回(TimeoutException,红)
            // 修复后:预算耗尽即返回(绿)
            future.get(2, TimeUnit.SECONDS);
            assertTrue(delivered.get() >= 2,
                    "必须真的消费过多条推送,否则是零命中假绿;预算也不得退化成 0/1");
        } finally {
            stop.set(true); // 让供给端收口:HEAD 下卡住的循环也能退出,不留失控线程
            future.cancel(true);
            pool.shutdownNow();
            System.setErr(original);
            client.close();
        }
    }

    @Test
    void finitePushBurstIsFullyConsumedAcrossTwoDrainCalls() throws Exception {
        int total = 300; // 大于单次预算 256:第二次 drainPush 必须接着消费,不得吞消息
        AtomicInteger remaining = new AtomicInteger(total);
        McpClient client = McpClient.connect(new PushTransport(() ->
                remaining.getAndDecrement() > 0 ? PUSH : null), "test");

        PrintStream original = silenceErr();
        try {
            client.drainPush();
            client.drainPush();
            assertEquals(0, Math.max(remaining.get(), 0),
                    "预算只限制单次消费,不得丢弃消息;剩余推送由下一次 RPC 入口继续消费");
        } finally {
            System.setErr(original);
            client.close();
        }
    }

    /**
     * 专家复核(第 8 批后):预算与队列容量必须是同一个数,不得各写一份 256。
     * 独立的两个硬编码一旦只改一个,「预算 &lt; 容量」会让洪泛时每轮都剩一堆消息没人收。
     */
    @Test
    void budgetMatchesPushQueueCapacity() throws Exception {
        java.lang.reflect.Field f = McpClient.class.getDeclaredField("DRAIN_PUSH_BUDGET");
        f.setAccessible(true);
        assertEquals(HttpTransport.PUSH_QUEUE_CAPACITY, f.getInt(null),
                "drainPush 预算必须直接取 HttpTransport.PUSH_QUEUE_CAPACITY,不能是独立硬编码");
        assertTrue(HttpTransport.TAIL_FLUSH_OFFER_TIMEOUT_MS > 0,
                "收尾尾帧的 offer 超时必须为正,否则退化成无条件丢帧");
    }

}
