package dev.jclaudecode.cli;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * REPL help 命令名覆盖纪律(第 5 批 B4,OPEN-ITEMS §6.2)。
 *
 * <p><b>为什么需要</b>:{@code HelpTextTest} 只守 TUI 的 help(由 {@link SlashCommands#ALL}
 * 生成);REPL 的 {@code Cli.help(PrintStream)} 是一整段手工维护的大文本,此前无人钉住它
 * 是否覆盖了全部命令名 —— 新增命令只加进 {@link SlashCommands#ALL} 与分派、忘了写进
 * REPL help,两端 help 就会静默漂移。
 *
 * <p><b>刻意只钉命令名覆盖,不钉逐字文案相同</b>:两端 help 不同源是 §2.8 挂账的
 * 结构性取舍,把"逐字一致"钉成测试等于把未做的重构钉成"已修"(§6.4 明确不建议)。
 *
 * <p><b>零豁免口径(第 5 批收口)</b>:B4 初版曾为别名 {@code /quit} 登记"等价覆盖"豁免
 * (help 只列主名 {@code /exit})。本批已在 {@code Cli.help} 的 {@code /exit} 行补上
 * {@code /quit} 别名说明,因此 {@link SlashCommands#names()} 里的**每个名字(含别名)**
 * 都必须逐字出现在 REPL help 文本中。这样纪律测试不再需要"已知差异"清单 ——
 * 与 {@code ToolDocDisciplineTest} 删除 {@code Goal} 豁免是同一条原则:
 * **能修的文档漂移当场修掉,别用豁免把它钉成常态**。
 */
class HelpParityDisciplineTest {

    @Test
    void replHelpCoversEveryCommandName() {
        Set<String> names = SlashCommands.names();
        // 自检:防"零命中假绿" —— 规格表为空或被抽成空集时,其余断言都不可信。
        assertFalse(names.isEmpty(), "SlashCommands.names() 不应为空");
        assertTrue(names.size() >= 20,
                "命令数异常偏少(" + names.size() + "),规格表或抽取逻辑可能失效,其余断言不可信");

        // 运行时捕获 Cli.help(out) 的真实产出:比源码扫描 help 字符串段更稳
        //(不依赖行号、字符串拼接形态,拿到的是真正打印给用户的内容)。
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        try (PrintStream ps = new PrintStream(buf, true, StandardCharsets.UTF_8)) {
            Cli.help(ps);
        }
        String help = buf.toString(StandardCharsets.UTF_8);
        assertFalse(help.isBlank(), "Cli.help(out) 未产出任何文本,名字覆盖断言会是假绿");

        Set<String> missing = new TreeSet<>();
        for (String name : names) {
            if (!help.contains(name)) {
                missing.add(name);
            }
        }

        // 严格零差异:主名与别名都必须逐字出现。新增/改名/漏写任一命令都会在此红,
        // 报出排序后的精确名字,不依赖任何豁免清单。
        assertEquals(Set.of(), missing,
                "Cli.help(out) 必须逐字覆盖 SlashCommands.names() 的全部名字(含别名);"
                        + "漏了就在 /exit 行或对应命令行补上");
    }
}
