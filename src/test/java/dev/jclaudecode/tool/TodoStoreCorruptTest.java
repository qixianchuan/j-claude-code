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
}
