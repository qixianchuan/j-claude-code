package dev.jclaudecode.tool;

import dev.jclaudecode.JccPaths;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 审查 §3.4(round 508):清单文件损坏时不得静默当空后覆盖。
 *
 * <p><b>要守的能力</b>:{@code readAll} 解析失败若静默返回空清单,下一次 {@code add} 就会
 * 用"只有新条目"的内容覆盖整个文件 —— 用户此前的全部任务被无声抹掉。这里断言损坏内容
 * 被保留为 {@code .corrupt} 副本(可恢复),再按空清单继续。
 */
class TodoStoreCorruptTest {

    @TempDir
    Path dir;

    @Test
    void corruptFileIsQuarantinedInsteadOfSilentlyOverwritten() throws Exception {
        Path file = JccPaths.projectAssetDir(dir).resolve("todos.json");
        Files.createDirectories(file.getParent());
        String broken = "{ this is not valid json";
        Files.writeString(file, broken);

        TodoStore store = new TodoStore(dir);
        assertTrue(store.list().isEmpty(), "损坏文件按空清单继续,不抛异常");

        Path corrupt = file.resolveSibling("todos.json.corrupt");
        assertTrue(Files.isRegularFile(corrupt),
                "损坏内容应被保留为 .corrupt,而不是被下一次写入直接抹掉");
        assertEquals(broken, Files.readString(corrupt), "保留的副本应是原始内容");
    }

    @Test
    void legalButMisshapenRootIsAlsoQuarantined() throws Exception {
        // R542(P2-5)：R508 只把“解析失败”归入损坏。但 `{}` 是**合法 JSON 且不是数组**
        //（空文件、被 git checkout/编辑器写坏成对象都是这种），旧 readAll 直接返回空清单且
        // **不留副本**，而下一次写入就是 writeAll 覆盖全文件 —— 用户清单无声消失。
        Path file = JccPaths.projectAssetDir(dir).resolve("todos.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{}");

        TodoStore store = new TodoStore(dir);
        assertTrue(store.list().isEmpty(), "异形内容按空清单继续,不抛");
        assertTrue(Files.isRegularFile(file.resolveSibling("todos.json.corrupt")),
                "形状不符（非数组）也应保留副本,不得静默丢弃");
    }

    @Test
    void unrecognizedItemsKeepACopyOfTheOriginal() throws Exception {
        // R542(P2-5) 条目级：status 不认识的条目旧实现整条静默跳过（不留副本）。
        // 现在告警 + 保留副本，但可用部分仍返回（不让一条坏数据抹掉整张清单）。
        Path file = JccPaths.projectAssetDir(dir).resolve("todos.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                [{"id":1,"text":"好的条目","status":"pending"},
                 {"id":2,"text":"坏状态","status":"doing"}]
                """);
        TodoStore store = new TodoStore(dir);
        assertEquals(1, store.list().size(), "可识别部分仍应可用");
        assertTrue(Files.isRegularFile(file.resolveSibling("todos.json.corrupt")),
                "有丢弃时必须留副本");
    }
}
