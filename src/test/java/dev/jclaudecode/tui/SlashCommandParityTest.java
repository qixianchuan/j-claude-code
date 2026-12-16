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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * REPL 与 TUI 的斜杠命令<b>集合一致性</b>守护(审查批次 10 严重 1;R527 第 3 步改为
 * "实现 vs 规格")。
 *
 * <p>规格在 {@link dev.jclaudecode.cli.SlashCommands}:本测试断言两侧源码的命令名集合
 * 与它一致。新增命令忘加规格、或加了规格漏实现,都会红。
 *
 * <p><b>本测试的边界(刻意说明,避免误以为它能守住行为)</b>:
 * <ul>
 *   <li>它只守<b>命令名集合</b>与<b>别名归属</b>。同一命令在两侧的参数解析、副作用、
 *       输出文案仍可能不同 —— 那类漂移要靠各自的用例守。</li>
 *   <li>源码侧仍按 {@code equals("/xxx")} 字面量抽取:若某处改成常量而非字面量,
 *       本测试会<b>误报</b>缺失。真发生时请同步更新抽取正则,而不是删测试。</li>
 *   <li>{@code /quit} 是 {@code /exit} 的别名,REPL/TUI 两端都接受;其行为等价性由
 *       {@code BranchNoticeIntegrationTest} 直驱验证。</li>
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

        // R527 第 3 步:命令名以 dev.jclaudecode.cli.SlashCommands 为测试期规格。
        // 本测试从"两侧字面量互相比对"升级为"两侧实现 vs 规格" —— 新增命令若忘了
        // 加规格、或加了规格却漏实现,都会红。
        Set<String> spec = new TreeSet<>(dev.jclaudecode.cli.SlashCommands.names());
        Set<String> primary = new TreeSet<>(dev.jclaudecode.cli.SlashCommands.ALL.stream()
                .map(dev.jclaudecode.cli.SlashCommands.Entry::name).toList());

        assertEquals(spec, repl,
                "REPL 必须实现全部主名与别名、且不得出现规格外的命令(差异即漂移)");
        assertEquals(spec, tui,
                "TUI 必须实现全部主名与别名、且不得出现规格外的命令");

        // 主名不得重复:TreeSet 会掩盖重复,故比较条数。
        assertEquals(primary.size(), dev.jclaudecode.cli.SlashCommands.ALL.size(),
                "规格中主名不得重复");

        // 别名归属必须显式:当前只有 /exit -> /quit。若将来新增别名,这里会红,
        // 提醒同步更新 TUI 实现与文档,而不是“名字总数碰巧对上”。
        var aliases = dev.jclaudecode.cli.SlashCommands.ALL.stream()
                .filter(e -> !e.aliases().isEmpty())
                .collect(java.util.stream.Collectors.toMap(
                        dev.jclaudecode.cli.SlashCommands.Entry::name,
                        dev.jclaudecode.cli.SlashCommands.Entry::aliases));
        assertEquals(java.util.Map.of("/exit", java.util.List.of("/quit")), aliases,
                "别名必须挂在正确的主名下");
    }

    @Test
    void unknownSlashCommandIsNotSentToTheModel() throws Exception {
        // 第 20 批:原实现只断言源码含 "未知命令:" 字面量(伪断言)。改为直接驱动
        // Fullscreen.slashCommand 行为:未知斜杠输入必须返回 true(已消费,submit 不再
        // 起 worker)并给出提示,而不是落回模型对话。
        Path dir = Files.createTempDirectory("jcc-slash-unknown");
        try (Fullscreen app = Fullscreen.forTest(new dev.jclaudecode.TestProvider(false),
                new dev.jclaudecode.tool.ToolRegistry(),
                dev.jclaudecode.tool.PermissionGate.defaults(),
                dev.jclaudecode.session.Session.create(dir), dir, false, null)) {
            boolean handled = app.slashCommand("/nope arg");
            assertTrue(handled, "未知斜杠命令必须被消费(返回 true),不能落入模型对话");
            String notice = app.stateForTest().notice;
            assertTrue(notice != null && notice.startsWith("未知命令: /nope"),
                    "应提示未知命令并带上命令词,实际 notice = " + notice);
        }
    }
}
