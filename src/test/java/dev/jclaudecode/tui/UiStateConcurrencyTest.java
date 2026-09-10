package dev.jclaudecode.tui;

import org.junit.jupiter.api.Test;

import java.util.ConcurrentModificationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * UiState 并发契约回归(notes/342,轮16):渲染线程在 {@code synchronized(state)} 下
 * 遍历 {@code toolEvents}(Layout.compose 同路径),与 worker 线程的
 * {@code addToolEvent} 并发时不得抛 {@link ConcurrentModificationException}。
 *
 * <p>修复前该测试用于复现(addToolEvent 锁 toolEvents、渲染锁 state,两把锁无互斥);
 * 修复后(统一到 state 锁)必须稳定全绿。</p>
 */
class UiStateConcurrencyTest {

    @Test
    void addToolEventConcurrentWithRenderIterationDoesNotThrow() throws Exception {
        UiState state = new UiState();
        AtomicBoolean stop = new AtomicBoolean(false);
        AtomicReference<Throwable> failure = new AtomicReference<>();

        // 模拟 worker 线程:高频插入工具事件(与 Fullscreen observer 回调同入口)
        Thread writer = new Thread(() -> {
            int i = 0;
            while (!stop.get() && failure.get() == null) {
                try {
                    state.addToolEvent("event-" + (i++));
                } catch (Throwable t) {
                    failure.set(t);
                }
            }
        });
        writer.start();
        try {
            // 模拟主线程渲染:Layout.compose 同路径(synchronized(state) 下遍历 toolEvents)
            for (int round = 0; round < 50_000 && failure.get() == null; round++) {
                try {
                    synchronized (state) {
                        for (String event : state.toolEvents) {
                            if (event.length() > 1_000) {
                                throw new AssertionError("不可能的长事件");
                            }
                        }
                    }
                } catch (ConcurrentModificationException | ArrayIndexOutOfBoundsException e) {
                    failure.set(e);
                }
            }
        } finally {
            stop.set(true);
            writer.join(5_000);
        }
        assertNull(failure.get(),
                () -> "渲染遍历与 worker 插入并发不得抛异常: " + failure.get());
        assertTrue(state.toolEvents.size() <= 50, "事件上限 50 不变");
    }
}
