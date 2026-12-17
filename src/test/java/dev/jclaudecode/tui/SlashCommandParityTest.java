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
 * REPL 与 TUI 的斜杠命令<b>分派覆盖</b>守护(审查批次 10 严重 1;R527 改为"实现 vs 规格";
 * 第 27 批起路由匹配收口到 {@link dev.jclaudecode.cli.SlashCommands#parse(String)})。
 *
 * <p>规格在 {@link dev.jclaudecode.cli.SlashCommands}:本测试断言 REPL 的
 * {@code "/xxx".equals(cmd)} 分支与 TUI 的 {@code switch case "/xxx"} 覆盖全部主名；
 * 别名与参数匹配规则由 {@code SlashCommands.parse} 统一处理并由 {@code SlashCommandsTest} 直测。
 *
 * <p><b>本测试的边界(刻意说明,避免误以为它能守住行为)</b>:
 * <ul>
 *   <li>它只守<b>主名分派覆盖</b>与<b>别名归属</b>。同一命令在两侧的参数解析、副作用、
 *       输出文案仍可能不同 —— 那类漂移要靠各自的用例守。</li>
 *   <li>源码侧按 {@code "/xxx".equals(cmd)}（REPL）与 {@code case "/xxx"}（TUI）字面量抽取：
 *       若改动分派写法，请同步更新抽取正则，而不是删测试。</li>
 *   <li>{@code /quit} 是 {@code /exit} 的别名,由 {@code SlashCommands.parse} 归一化;
 *       其行为等价性由 REPL/TUI 逐命令矩阵测试直驱验证。</li>
 * </ul>
 */
class SlashCommandParityTest {

    /** REPL 分派分支写法：{@code "/xxx".equals(cmd)}。 */
    private static final Pattern REPL_CMD = Pattern.compile("\"(/[a-z0-9-]+)\"\\.equals\\(cmd\\)");
    /** TUI 分派 switch 分支写法：{@code case "/xxx" ->}。 */
    private static final Pattern TUI_CMD = Pattern.compile("case\\s+\"(/[a-z0-9-]+)\"\\s*->");
    /** 先剥注释,否则源码里任何一句"例如 equals(\"/x\")"的举例都会被当成真命令。 */
    private static final Pattern LINE_COMMENT = Pattern.compile("//.*$", Pattern.MULTILINE);
    private static final Pattern BLOCK_COMMENT = Pattern.compile("/\\*.*?\\*/", Pattern.DOTALL);

    private static Set<String> commandsIn(String relPath, Pattern pattern) throws IOException {
        Path src = Path.of("src", "main", "java", "dev", "jclaudecode", relPath);
        if (!Files.isRegularFile(src)) {
            fail("找不到源文件(工作目录应为项目根): " + src);
        }
        String text = Files.readString(src, StandardCharsets.UTF_8);
        String code = BLOCK_COMMENT.matcher(LINE_COMMENT.matcher(text).replaceAll("")).replaceAll("");
        Set<String> out = new LinkedHashSet<>();
        Matcher m = pattern.matcher(code);
        while (m.find()) {
            out.add(m.group(1));
        }
        return out;
    }

    @Test
    void replAndTuiDispatchEverySpecPrimaryName() throws Exception {
        Set<String> repl = new TreeSet<>(commandsIn(Path.of("cli", "Cli.java").toString(), REPL_CMD));
        Set<String> tui = new TreeSet<>(commandsIn(Path.of("tui", "Fullscreen.java").toString(), TUI_CMD));

        // 命令名以 dev.jclaudecode.cli.SlashCommands 为单一规格；两侧都必须覆盖全部主名、不得出现规格外命令。
        Set<String> primary = new TreeSet<>(dev.jclaudecode.cli.SlashCommands.ALL.stream()
                .map(dev.jclaudecode.cli.SlashCommands.Entry::name).toList());

        assertEquals(primary, repl,
                "REPL 必须按 SlashCommands.parse 归一化后的主名分派全部命令、且不得出现规格外命令(差异即漂移)");
        assertEquals(primary, tui,
                "TUI 必须按 SlashCommands.parse 归一化后的主名分派全部命令、且不得出现规格外命令");

        // 主名不得重复:TreeSet 会掩盖重复,故比较条数。
        assertEquals(primary.size(), dev.jclaudecode.cli.SlashCommands.ALL.size(),
                "规格中主名不得重复");

        // 别名归属必须显式且由 parse 归一化到主名：当前只有 /exit -> /quit。
        var aliases = dev.jclaudecode.cli.SlashCommands.ALL.stream()
                .filter(e -> !e.aliases().isEmpty())
                .collect(java.util.stream.Collectors.toMap(
                        dev.jclaudecode.cli.SlashCommands.Entry::name,
                        dev.jclaudecode.cli.SlashCommands.Entry::aliases));
        assertEquals(java.util.Map.of("/exit", java.util.List.of("/quit")), aliases,
                "别名必须挂在正确的主名下");
        for (var e : dev.jclaudecode.cli.SlashCommands.ALL) {
            for (String alias : e.aliases()) {
                var inv = dev.jclaudecode.cli.SlashCommands.parse(alias);
                assertTrue(inv != null && e.name().equals(inv.name()),
                        "别名应归一化到主名: " + alias + " -> " + inv);
            }
        }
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
