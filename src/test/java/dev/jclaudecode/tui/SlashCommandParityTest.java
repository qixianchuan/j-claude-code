package dev.jclaudecode.tui;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * REPL 与 TUI 的斜杠命令<b>集合一致性</b>守护(审查批次 10 严重 1)。
 *
 * <p>两套命令面各自实现(REPL 在 {@code Cli},全屏 TUI 在 {@code Fullscreen}),
 * 历史上已出现过漂移。手工维护 30 来个命令名两处对齐既费劲又易漏,而命令名在源码里
 * 就是 {@code equals("/xxx")} 这样的字面量 —— 可以直接从源码里抽出来比对,让漂移
 * 在 CI 里变红。
 *
 * <p><b>本测试的边界(刻意说明,避免误以为它能守住行为)</b>:
 * <ul>
 *   <li>它只守<b>命令名集合</b>。同一命令在两侧的参数解析、副作用、输出文案
 *       仍可能不同 —— 那类漂移要靠各自的用例守。</li>
 *   <li>它按源码字面量抽取,因此若某处改成用常量而非字面量,本测试会<b>误报</b>缺失。
 *       真发生时请同步更新抽取正则,而不是删测试。</li>
 * </ul>
 */
class SlashCommandParityTest {

    private static final Pattern CMD = Pattern.compile("equals\\(\"(/[a-z0-9-]+)\"");
    /** 先剥注释,否则源码里任何一句"例如 equals(\"/x\") || startsWith(\"/x kill\")"的举例都会被当成真命令。 */
    private static final Pattern LINE_COMMENT = Pattern.compile("//.*$", Pattern.MULTILINE);
    private static final Pattern BLOCK_COMMENT = Pattern.compile("/\\*.*?\\*/", Pattern.DOTALL);

    private static Set<String> commandsIn(String relPath) throws IOException {
        Path src = Path.of("src", "main", "java", "dev", "jclaudecode", relPath);
        if (!Files.isRegularFile(src)) {
            fail("找不到源文件(工作目录应为项目根): " + src);
        }
        String text = Files.readString(src, StandardCharsets.UTF_8);
        String code = BLOCK_COMMENT.matcher(LINE_COMMENT.matcher(text).replaceAll("")).replaceAll("");
        Set<String> out = new LinkedHashSet<>();
        Matcher m = CMD.matcher(code);
        while (m.find()) {
            out.add(m.group(1));
        }
        return out;
    }

    @Test
    void replAndTuiExposeTheSameCommandNames() throws Exception {
        Set<String> repl = new TreeSet<>(commandsIn(Path.of("cli", "Cli.java").toString()));
        Set<String> tui = new TreeSet<>(commandsIn(Path.of("tui", "Fullscreen.java").toString()));

        Set<String> onlyRepl = new TreeSet<>(repl);
        onlyRepl.removeAll(tui);
        Set<String> onlyTui = new TreeSet<>(tui);
        onlyTui.removeAll(repl);

        // 已知且可接受的差异:/quit 只在 TUI 有;REPL 侧接受不带斜杠的 "quit"/"exit"
        // (见 Cli 的 input.equals("exit") || input.equals("/exit") || input.equals("quit")),
        // 是 REPL 的刻意便利,不是漂移。
        onlyTui.remove("/quit");

        assertTrue(onlyRepl.isEmpty(),
                "REPL 有而 TUI 没有的命令(新增命令时两处都要实现): " + onlyRepl);
        assertTrue(onlyTui.isEmpty(),
                "TUI 有而 REPL 没有的命令(新增命令时两处都要实现): " + onlyTui);
    }

    @Test
    void unknownSlashCommandIsNotSentToTheModel() throws Exception {
        // 兜底逻辑本身:slash 开头且未匹配任何命令时,必须被识别为"已处理"(返回 true)
        // 并给出提示,而不是原样落回对话流。
        Path src = Path.of("src", "main", "java", "dev", "jclaudecode", "tui", "Fullscreen.java");
        String raw = Files.readString(src, StandardCharsets.UTF_8);
        String code = BLOCK_COMMENT.matcher(LINE_COMMENT.matcher(raw).replaceAll("")).replaceAll("");

        assertTrue(code.contains("未知命令:"),
                "TUI 应有未知命令兜底提示,否则 /tasks xyz 这类输入会被当普通消息发给模型");
    }
}
