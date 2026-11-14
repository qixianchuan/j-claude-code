package dev.jclaudecode.cli;

import dev.jclaudecode.tool.GoalTool;
import dev.jclaudecode.tool.TaskTool;
import dev.jclaudecode.tool.TodoTool;
import dev.jclaudecode.tool.ToolSpec;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 工具名 ↔ 文档工具表纪律(第 5 批 B5,OPEN-ITEMS §6.3)。
 *
 * <p><b>为什么需要</b>:第 4 批刚把 README 工具表里的 {@code Goal} 修成 {@code goal}
 * (4A D1-5),但那是一次性人工修正,没有机制防它再漂回去;工具名是模型调用契约,
 * 大小写敏感,文档写成 {@code Goal} 会让读者/规则配置照错名字写。
 *
 * <p>比对口径:从 {@code Cli.defaultTools()} + 三处条件注册 + 各 {@code Tool.spec().name()}
 * 抽<b>实际工具名集合</b>,与 README / USAGE 工具表首列做<b>大小写敏感</b>比对。
 * 沿用 {@code SingleExitDisciplineTest} / {@code PathBoundaryDisciplineTest} 的
 * "源码扫描 + 已知项登记"模式:已知挂账差异显式登记,其余任何漂移都会红。
 *
 * <p><b>本批只读文档、不改文档</b>:发现的不一致写进报告,不在此修 README/USAGE。
 */
class ToolDocDisciplineTest {

    /**
     * 演进说明(2026-11-15 第 5 批):USAGE.md 工具表原把 {@code goal} 写成 {@code Goal},
     * 曾以 KNOWN_USAGE_EXTRA/MISSING 登记为挂账。本批已把两处文档同步为 {@code goal},
     * 故**删除豁免**,USAGE 与 README 一样做严格双向零差异断言 —— 不再需要"已知差异"清单。
     */

    @Test
    void toolTableFirstColumnsMatchSourceNamesCaseSensitively() throws IOException {
        Set<String> source = sourceToolNames();
        // 自检:防"零命中假绿" —— 源码集合或某个文档表格抽成空集,差异断言都不可信。
        assertEquals(14, source.size(), "内置工具应为 14 个(defaultTools 11 + Todo/task/goal)");
        assertFalse(source.isEmpty());

        Set<String> readme = docFirstColumn(Path.of("README.md"), "### 14 个内置工具");
        Set<String> usage = docFirstColumn(Path.of("USAGE.md"), "## 工具列表");
        assertEquals(14, readme.size(), "README 工具表应解析出 14 行(表格定位可能失效)");
        assertEquals(14, usage.size(), "USAGE 工具表应解析出 14 行(表格定位可能失效)");

        // 大小写敏感比对:文档首列集合与源码工具名集合必须逐字一致。
        assertEquals(Set.of(), minus(readme, source),
                "README 工具表首列出现源码外的工具名(大小写敏感)");
        assertEquals(Set.of(), minus(source, readme),
                "README 工具表首列漏了源码工具名(大小写敏感)");

        // USAGE 与 README 同口径:严格双向零差异(第 5 批已同步 goal 命名,无需豁免)。
        assertEquals(Set.of(), minus(usage, source),
                "USAGE 工具表首列出现源码外的工具名(大小写敏感)");
        assertEquals(Set.of(), minus(source, usage),
                "USAGE 工具表首列漏了源码工具名(大小写敏感)");
    }

    /**
     * 抽"实际工具名集合":{@code Cli.defaultTools()} 的 11 个内置工具,加上三处条件注册的
     * Todo / task / goal,名字一律取各自的 {@code spec().name()}(不硬编码字面量,
     * 源码改名会立刻在这里体现)。
     *
     * <p><b>MCP 动态工具刻意排除</b>:它们由 .mcp.json 在运行时注册、名字是
     * {@code <server>_<tool>} 形态且不确定,不属于静态文档可比对的集合;
     * {@code defaultTools()} 本身也不含 MCP,天然排除。
     */
    private static Set<String> sourceToolNames() {
        Set<String> out = new LinkedHashSet<>();
        for (ToolSpec spec : Cli.defaultTools().specs()) {
            out.add(spec.name());
        }
        // 条件注册:spec() 不依赖构造入参,传 null 只为拿到契约里的真实名字
        out.add(new TodoTool(null).spec().name());
        out.add(new TaskTool(null).spec().name());
        out.add(new GoalTool(null, null).spec().name());
        return out;
    }

    /**
     * 读指定标题下那张 markdown 表格的<b>首列</b>,去掉 {@code **} / 反引号等强调标记,
     * 跳过表头({@code 工具})与分隔行({@code ---})。标题行之后第一张表格结束即停,
     * 避免把后面别的表格(斜杠命令表、环境变量表)误收进来。
     */
    private static Set<String> docFirstColumn(Path file, String heading) throws IOException {
        assertTrue(Files.isRegularFile(file),
                "找不到文档(工作目录应为项目根): " + file.toAbsolutePath());
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        Set<String> out = new LinkedHashSet<>();
        boolean inSection = false;
        boolean collecting = false;
        for (String line : lines) {
            if (!inSection) {
                if (line.startsWith(heading)) {
                    inSection = true;
                }
                continue;
            }
            if (line.startsWith("|")) {
                collecting = true;
                String[] cells = line.split("\\|", -1);
                if (cells.length < 2) {
                    continue;
                }
                String first = cells[1].replace("**", "").replace("`", "").trim();
                if (first.isEmpty() || first.equals("工具") || first.matches("[-: ]+")) {
                    continue;
                }
                out.add(first);
            } else if (collecting) {
                break; // 第一张表格已结束
            }
        }
        assertTrue(inSection, "未定位到工具表标题: " + heading + " (" + file + ")");
        return out;
    }

    /** 集合差 a - b(大小写敏感,TreeSet 便于失败信息可读)。 */
    private static Set<String> minus(Set<String> a, Set<String> b) {
        Set<String> out = new TreeSet<>(a);
        out.removeAll(b);
        return out;
    }
}
