package dev.jclaudecode.loop;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 8 批 · §2.3 零豁免结构纪律测试:取消标志只允许在 {@code runOnce} 入口清零一次。
 *
 * <p><b>为什么用结构断言而不是时序压测</b>:批次 2 定位的剩余缺陷是
 * {@code :753 检查 → 下一轮 while 顶部 :572 无条件清零}之间的<b>微秒级轮次边界窗口</b>。
 * 用多线程去撞这个窗口属概率性用例,CI 上既可能假绿也可能假红。真正可钉住的是
 * <b>结构不变量</b>:清零语句必须位于 while 循环体之外、且全仓只有一处。
 * 只要它在 while 内,每工具轮都会抹一次标志,窗口必然存在;移到入口则窗口消失。
 *
 * <p><b>先红后绿</b>:本测试写于生产改动之前 —— 修复前 {@code cancelRequested = false}
 * 位于 while 内(第 572 行),本测试精确变红;把清零移到 {@code runOnce} 入口后变绿。
 *
 * <p><b>不碰的红线</b>:{@code FullscreenLifecycleTest} 按字段名反射读
 * {@code cancelRequested}(boolean),{@code TurnCancelTest} 断言下一轮 runOnce 后标志为 false。
 * 方案 A 只挪动赋值位置,字段名、类型、可见性、入口清零语义全不变,两条红线保持原样全绿。
 */
class AgentLoopTurnBoundaryCancelDisciplineTest {

    private static final Path SRC = Path.of("src", "main", "java", "dev", "jclaudecode",
            "loop", "AgentLoop.java");

    private static final String RESET = "cancelRequested = false;";

    @Test
    void cancelFlagIsClearedOnceAndOnlyOutsideTheToolTurnLoop() throws IOException {
        assertTrue(Files.isRegularFile(SRC), "被测源文件不存在: " + SRC.toAbsolutePath());
        String source = Files.readString(SRC, StandardCharsets.UTF_8);

        int runOnce = source.indexOf("public TurnResult runOnce(");
        assertTrue(runOnce > 0, "找不到 runOnce 入口,扫描器失效");

        int loop = source.indexOf("while (true)", runOnce);
        assertTrue(loop > runOnce, "找不到工具轮 while 循环,扫描器失效");

        int first = source.indexOf(RESET);
        assertTrue(first > 0, "找不到清零语句 —— 扫描器连目标形态都认不出,其余断言会是假绿");

        int occurrences = 0;
        for (int i = source.indexOf(RESET); i >= 0; i = source.indexOf(RESET, i + RESET.length())) {
            occurrences++;
        }
        assertEquals(1, occurrences,
                "取消标志只允许一处清零;多处清零意味着又有人在每个工具轮里抹标志");

        assertTrue(first > runOnce,
                "清零必须位于 runOnce 方法体内(不能在字段声明或别的方法里)");
        assertTrue(first < loop,
                "清零仍在工具轮 while 循环体内 —— 每个工具轮都会把刚到达的 ESC 抹掉。"
                        + "应把它移到 runOnce 入口(while 之前),一次用户消息只清一次。"
                        + "见 docs/OPEN-ITEMS.md §2.3 与第 8 批报告。");
    }
}
