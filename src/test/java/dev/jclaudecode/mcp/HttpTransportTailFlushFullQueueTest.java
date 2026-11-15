package dev.jclaudecode.mcp;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 8 批 · C 路候选 2:GET 下行流收尾冲刷在「队列满」时不得阻塞。
 *
 * <p><b>缺陷链</b>:server 高频推送灌满 256 槽 → 生产者阻塞在 {@code pushQueue.put} →
 * {@code close()} 置 {@code closed} 并 {@code interrupt()} → 守护线程 catch 里恢复中断位 →
 * {@code finally} 调 {@code flushGetStreamTail},该方法先 {@code Thread.interrupted()}
 * <b>消费掉</b>中断位,再用 {@code put} 面对满队列且无后续消费者 → 永久挂住。
 * 于是 {@code drainGetStream} 的 finally 后半段({@code getStreamUnavailable=true}、
 * {@code getIn=null}、{@code in.close()})全部不执行,"下行流已死"的终态不变量失效。
 *
 * <p><b>既有测试为什么漏掉</b>:{@code McpPushConsumeTest.closeStopsGetStreamThreadWithin5s}
 * 用零推送(队列空),{@code HttpTransportGetStreamTailFlushTest.closeExitFlushesTailFrame}
 * 只发 1 条哨兵 + 1 条半帧(队列远未满),都没有构造「满队列 + 有半帧」组合。
 *
 * <p><b>先红后绿</b>:HEAD 下 {@code flushGetStreamTail} 用 {@code put},本测试
 * {@code Future.get(2s)} 精确超时变红;改为有界 {@code offer} 后变绿。
 */
class HttpTransportTailFlushFullQueueTest {

    private static final String TAIL = "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/tail\"}";

    private static HttpTransport newTransport() {
        // 不需要真的连上:本测试只调私有的收尾冲刷方法,不发网络请求。
        return new HttpTransport("http://127.0.0.1:1/mcp", Map.of());
    }

    @SuppressWarnings("unchecked")
    private static ArrayBlockingQueue<String> queueOf(HttpTransport t) throws Exception {
        Field f = HttpTransport.class.getDeclaredField("pushQueue");
        f.setAccessible(true);
        return (ArrayBlockingQueue<String>) f.get(t);
    }

    private static SseFrameParser halfFrame() {
        SseFrameParser parser = new SseFrameParser();
        parser.feedLine("data: " + TAIL); // 刻意不带空行,留在 flush() 里
        assertTrue(parser.hasPartialFrame(), "必须先造出半帧,否则本用例零命中假绿");
        return parser;
    }

    private static void invokeTailFlush(HttpTransport t, SseFrameParser parser) throws Exception {
        Method m = HttpTransport.class.getDeclaredMethod("flushGetStreamTail", SseFrameParser.class);
        m.setAccessible(true);
        m.invoke(t, parser);
    }

    @Test
    void tailFlushIsBoundedWhenPushQueueIsFull() throws Exception {
        HttpTransport t = newTransport();
        ArrayBlockingQueue<String> queue = queueOf(t);
        int i = 0;
        while (queue.remainingCapacity() > 0) {
            queue.offer("filler-" + i++);
        }
        assertEquals(0, queue.remainingCapacity(), "队列必须先灌满");

        SseFrameParser parser = halfFrame();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        Future<?> future = pool.submit(() -> {
            try {
                invokeTailFlush(t, parser);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        try {
            // HEAD:put() 在满队列上永久阻塞 → TimeoutException(红)
            // 修复后:有界 offer 立即/短时返回(绿)
            future.get(2, TimeUnit.SECONDS);
        } finally {
            future.cancel(true); // put 被中断后由原 catch 恢复中断位,线程可干净退出
            pool.shutdownNow();
            t.close();
        }
    }

    @Test
    void tailFrameIsStillDeliveredWhenQueueHasRoom() throws Exception {
        HttpTransport t = newTransport();
        try {
            invokeTailFlush(t, halfFrame());
            assertEquals(TAIL, t.pollPush(),
                    "队列有空位时收尾尾帧必须照常入队,不得因为改成有界 offer 而丢帧");
        } finally {
            t.close();
        }
    }
}
