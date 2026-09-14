package dev.jclaudecode.tool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 任务清单容量上限测试(round 498)。
 *
 * <p><b>为什么要有这组用例</b>:{@code TodoStore.MAX_ITEMS} 此前<b>只有常量与注释</b>
 * —— 注释写着"超过就该拆任务/清完成项,而不是无限堆积",代码里却没有任何地方消费它。
 * 那是典型的"文档说的和代码做的不一样":常量给出了一种保证,而实际行为是不设防。
 * 本轮把它变成真护栏,这里钉住护栏的三条性质:
 * <ol>
 *   <li>满了<b>明确拒绝</b>,而不是无限堆积;</li>
 *   <li>拒绝时<b>不得静默丢弃</b>任何既有条目(悄悄挤掉最旧的那条是最难查的失败方式);
 *       被拒绝的新条目也不能偷偷出现;</li>
 *   <li>上限<b>不粘</b>:腾出位置后应立刻可以再新增。</li>
 * </ol>
 */
class TodoStoreCapTest {

    @TempDir
    Path dir;

    private static void fill(TodoStore store) throws IOException {
        for (int i = 0; i < TodoStore.MAX_ITEMS; i++) {
            store.add("任务 " + i);
        }
    }

    @Test
    void refusesWhenFullInsteadOfGrowingWithoutBound() throws Exception {
        TodoStore store = new TodoStore(dir);
        fill(store);
        assertEquals(TodoStore.MAX_ITEMS, store.list().size());

        IOException e = assertThrows(IOException.class, () -> store.add("再塞一个"));

        assertTrue(e.getMessage().contains("已满"), "错误要说清是清单已满: " + e.getMessage());
        assertTrue(e.getMessage().contains(String.valueOf(TodoStore.MAX_ITEMS)),
                "错误要给出上限数字,便于模型据此清理: " + e.getMessage());
        assertEquals(TodoStore.MAX_ITEMS, store.list().size(),
                "拒绝时不得静默丢弃任何既有条目");
        assertTrue(store.list().stream().noneMatch(t -> t.text().equals("再塞一个")),
                "被拒绝的条目不得出现在清单里");
    }

    @Test
    void capIsNotStickyAfterRemovingAnItem() throws Exception {
        TodoStore store = new TodoStore(dir);
        fill(store);
        // 先删一条腾位置:此时再加必须成功 —— 上限是"当前容量"而不是"一次性额度"
        assertTrue(store.remove(store.list().get(0).id()));

        store.add("腾出位置后可以再加");

        assertEquals(TodoStore.MAX_ITEMS, store.list().size());
        assertTrue(store.list().stream().anyMatch(t -> t.text().equals("腾出位置后可以再加")));
    }

    /** 未满时一切照旧(上限不能扫到正常路径)。 */
    @Test
    void normalAddsAreUnaffectedBelowTheCap() throws Exception {
        TodoStore store = new TodoStore(dir);
        for (int i = 0; i < 3; i++) {
            store.add("普通任务 " + i);
        }
        assertEquals(3, store.list().size());
    }
}
