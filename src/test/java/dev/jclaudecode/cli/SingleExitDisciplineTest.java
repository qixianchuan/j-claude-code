package dev.jclaudecode.cli;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 单一出口纪律扫描（R546）：把 R541~R545 四批半收口的东西从"写在 javadoc 里"变成"机制拦得住"。
 *
 * <p><b>为什么需要这一类测试</b>：四批复审暴露的 18 处同族漏网全部来自同一件事 ——
 * 某个纪律（原子写、截断不拆代理对、字符集、路径边界）在 A 处修好了，B 处还留着自己那份实现，
 * 而"要调用公共出口"这件事只写在调用方的注释里。注释拦不住新代码，也拦不住下一个人复制粘贴。
 * 所以这里对 {@code src/main} 的源码做一次静态扫描：命中"裸实现"形态即失败，并指明该走哪个出口。
 *
 * <p><b>规则刻意保持可判定、低误报</b>：只钉那些"形态本身就能确定是同一件事"的写法，
 * 不去猜语义（例如结构性 {@code substring(0, colon)} 切分键值完全合法，规则只抓
 * "截断 + 省略号/截断标记"这种展示/发送语义的切法）。
 */
class SingleExitDisciplineTest {

    private static final Path MAIN = Path.of("src", "main", "java");

    /** 出口自身的实现文件（它们本来就是那份实现，不参与扫描）。 */
    private static final List<String> EXITS = List.of(
            "PathSafety.java", "TruncateService.java", "ShellRunner.java", "ToolRegistry.java");

    private static List<Path> sources() throws IOException {
        try (Stream<Path> walk = Files.walk(MAIN)) {
            return walk.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".java"))
                    .filter(p -> EXITS.stream().noneMatch(e -> p.getFileName().toString().equals(e)))
                    .toList();
        }
    }

    /** 收集某个正则在全仓 main 源码里的命中位置（file:line）。 */
    private static List<String> hits(String regex) throws IOException {
        List<String> out = new ArrayList<>();
        for (Path p : sources()) {
            List<String> lines = Files.readAllLines(p, StandardCharsets.UTF_8);
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                // 注释行不参与判定:扫描查的是"实际写法",不是"提到这个写法"
                if (line.strip().startsWith("//") || line.strip().startsWith("*")
                        || line.strip().startsWith("/*")) {
                    continue;
                }
                if (line.matches(".*" + regex + ".*")) {
                    out.add(MAIN.relativize(p) + ":" + (i + 1));
                }
            }
        }
        return out;
    }

    @Test
    void noNonAtomicJsonWritesViaJacksonToFile() throws IOException {
        // Jackson 的 writeValue(File) 是原地截断写：中途失败留半截 JSON。本仓已把这些文件的
        // 半截形态判定为"该层/该检查点不存在"（deny 规则静默消失、检查点不可恢复 = fail-open），
        // 所以统一走 PathSafety.atomicReplace。R541 修了 settings 与信任台账，R546 修掉 Checkpoints
        // manifest —— 这条规则保证不再有第五处。
        assertTrue(hits(".*writeValue\\([^)]*toFile\\(\\).*").isEmpty(),
                "禁止 writeValue(...toFile()) 这种非原子 JSON 写，请改走 PathSafety.atomicReplace"
                        + "（写字符串后原子移动）。命中: " + hits(".*writeValue\\([^)]*toFile\\(\\).*"));
    }

    @Test
    void noFixedTempSiblingNames() throws IOException {
        // R523/R541/R544 反复踩过：固定 `<目标>.tmp` 在并发或跨进程时会互相覆盖，
        // 还可能把别人的半截临时文件移成正式文件。唯一名由 PathSafety.uniqueTempSibling 提供。
        assertTrue(hits(".*resolveSibling\\([^)]*\\+ *\"\\.tmp\".*").isEmpty(),
                "禁止拼接固定 .tmp 临时名，请用 PathSafety.uniqueTempSibling / atomicReplace。命中: "
                        + hits(".*resolveSibling\\([^)]*\\+ *\"\\.tmp\".*"));
    }

    @Test
    void noDisplayTruncationByRawSubstring() throws IOException {
        // 按 char 下标截断会把代理对劈成半个（实测可编码性为 false），而这类文本会进终端、
        // 进 notice、甚至作为摘要输入发给模型。统一走 TruncateService.safeCut。
        // 只抓"截断 + 省略号/截断标记"的展示语义切法；结构性切分(substring(0, colon)) 不在此列。
        List<String> bad = new ArrayList<>(hits(".*substring\\(0, *[^)]*\\) *\\+ *\"…\".*"));
        bad.addAll(hits(".*substring\\(0, *[^)]*\\) *\\+ *\"\\\\n?\\[truncated].*"));
        assertTrue(bad.isEmpty(),
                "展示/发送用文本截断必须走 TruncateService.safeCut（不拆代理对）。命中: " + bad);
    }

    @Test
    void noDefaultCharsetForProcessOutput() throws IOException {
        // JDK 18+ 的 defaultCharset 恒 UTF-8，而中文 Windows 控制台子进程按 OEM 代码页输出；
        // ShellRunner.outputCharset() 就是为此存在（R546 修掉 TestsPassValidator 的最后一处）。
        assertTrue(hits(".*Charset\\.defaultCharset\\(\\).*").isEmpty(),
                "禁止用 Charset.defaultCharset() 解读子进程/平台输出，请用 ShellRunner.outputCharset()。命中: "
                        + hits(".*Charset\\.defaultCharset\\(\\).*"));
    }
}
