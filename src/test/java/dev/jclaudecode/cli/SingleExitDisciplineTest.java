package dev.jclaudecode.cli;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 单一出口纪律扫描（R546）：把 R541~R545 四批收口的东西从"写在 javadoc 里"变成"机制拦得住"。
 *
 * <p><b>为什么需要这一类测试</b>：四批复审暴露的 18 处同族漏网全部来自同一件事 —— 某个纪律
 * （原子写、截断不拆代理对、字符集）在 A 处修好了，B 处还留着自己那份实现，而"要调用公共出口"
 * 只写在调用方的注释里。注释拦不住新代码，也拦不住下一个人复制粘贴。
 *
 * <p><b>规则刻意可判定、低误报</b>：只钉"形态本身就等于同一件事"的写法，不猜语义。例：全仓约
 * 50 处 {@code substring(0, }，绝大多数是结构性切分（{@code substring(0, colon)} 取键名），
 * 完全合法；规则只抽"截断 + 省略号/截断标记"这种展示或发送语义的切法。
 *
 * <p><b>已知局限</b>（宁窄勿宽，才敢长期留在 CI 上）：按行判定，跳过以 {@code //}、{@code *}、
 * {@code /*} 开头的行 —— 所以<b>行尾注释里的同形态写法不算违规</b>；也不跨行识别（把违例拆进
 * 换行链式调用会漏）。新增规则前必须先确认它在存量代码上零命中。
 */
class SingleExitDisciplineTest {

    private static final Path MAIN = Path.of("src", "main", "java");

    /**
     * 出口自身所在文件：它们就是那份实现，不参与扫描。
     * 只列本次三条规则真正涉及的三个出口 —— 别把无关文件塞进白名单，那会让它慢慢变成免检名单。
     */
    private static final List<String> EXIT_FILES = List.of(
            "PathSafety.java",       // atomicReplace / atomicReplaceFrom / uniqueTempSibling
            "TruncateService.java",  // safeCut / truncate
            "ShellRunner.java");     // outputCharset(内部两处 defaultCharset 是合法回退)

    private static List<Path> sources;

    @BeforeAll
    static void loadSources() throws IOException {
        // fail-fast：本测试按仓库根相对路径取源码。若工作目录变了(换模块运行、IDE 配置改动)，
        // Files.walk 抛 NoSuchFileException 或扫到 0 个文件，所有规则都会因"零命中"而通过 ——
        // 那是纪律测试最危险的失效模式(比没有测试更糟:它让人以为纪律在被守着)。
        assertTrue(Files.isDirectory(MAIN),
                "扫描根目录不存在，纪律扫描等于什么都没测: " + MAIN.toAbsolutePath()
                        + " —— 本测试必须在仓库根运行");
        try (Stream<Path> walk = Files.walk(MAIN)) {
            sources = walk.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".java"))
                    .filter(p -> EXIT_FILES.stream()
                            .noneMatch(e -> p.getFileName().toString().equals(e)))
                    .toList();
        }
        assertTrue(sources.size() > 50,
                "只扫到 " + sources.size() + " 个源文件，不像全仓 —— 扫描根路径可能错了");
    }

    /** 某字面量在全仓 main 源码（排除出口自身与注释行）里的命中位置 {@code file:line}。 */
    private static List<String> hits(String literal) throws IOException {
        return hitsWhere(s -> s.contains(literal));
    }

    /** 自定义判定版的扫描（需要“多个条件同现”时用，避开单字面量过宽/过窄）。 */
    private static List<String> hitsWhere(java.util.function.Predicate<String> matcher) throws IOException {
        List<String> out = new java.util.ArrayList<>();
        for (Path p : sources) {
            List<String> lines = Files.readAllLines(p, StandardCharsets.UTF_8);
            for (int i = 0; i < lines.size(); i++) {
                String code = lines.get(i).strip();
                // 注释行不参与判定：查的是"实际写法"，提到某个写法不算违规
                if (code.startsWith("//") || code.startsWith("*") || code.startsWith("/*")) {
                    continue;
                }
                if (matcher.test(code)) {
                    out.add(MAIN.relativize(p) + ":" + (i + 1));
                }
            }
        }
        return out;
    }

    /**
     * “展示/发送语义的裸截断”规则谓词：必须 {@code substring(} 与**截断标记**同现。
     *
     * <p><b>R548(P2)：旧谓词只认恰好是省略号的字面量，覆盖范围远比它宣称的窄</b>。
     * 它要求 {@code code.contains("\"…\"")} —— 即源码里必须出现 {@code "…"} 这个
     * **完整字符串字面量**。而真实的截断标注几乎从不这么写：都是
     * {@code "…(超长已截断)"}、{@code "…(文件过大,已截断)"} 这类长串。
     * 实测（用旧谓词扫全仓 main）漏掉了三条：
     * <pre>
     *   BashTool.java      command.substring(0, 50) + "..."
     *   BashTool.java      同上（取消分支）
     *   WebFetchTool.java  output.substring(0, maxChars) + "\n…(超长已截断;..."
     * </pre>
     * 这些都是"直接进 {@code tool_result} 或终端"的展示截断，正是本规则声称要守的形态。
     * 纪律测试只能抓一种写法，比没有测试更糟 —— 它让人以为纪律在被守着。
     *
     * <p>新谓词改按<b>截断语义</b>判定：{@code substring(} 与任一种"省略号/截断标记"同现。
     * 宁可放宽（多处几处需人工判性质、登记豁免），也不要窄到漏掉整类违规 ——
     * 与 {@code PathBoundaryDisciplineTest} 的取舍一致。
     */
    private static final java.util.function.Predicate<String> DISPLAY_TRUNCATION = code -> {
        // R548(P2)：先剥行尾注释再判 —— "截断标记"必须是**代码里真的拼进了结果**，
        // 而不是行尾注释里举例说明的文本。实例：ProxySettings 的
        // `String rest = body.substring(at); // "@host:port..."(保守起见,原样返回)`
        // 含 substring 也含 "..."，但它既没截断也没拼进返回值。
        // 判据：注释起点(不在引号内的 //)之后的全部内容不参与匹配。
        String effective = stripTrailingLineComment(code);
        if (!effective.contains("substring(")) {
            return false;
        }
        int sub = effective.indexOf("substring(");
        String tail = effective.substring(sub);
        return tail.contains("…")
                || tail.contains("...")
                || tail.contains("已截断")
                || tail.contains("[truncated]")
                || tail.contains("超长");
    };

    /**
     * 剥掉行尾 {@code //} 注释（引号内的 {@code //} 不算，如 {@code "https://x"}）。
     *
     * <p>只处理"单引号/双引号成对出现"的常见形态；字符串里含未转义引号的行会保守地
     * 少剥一点 —— 对本规则的用途（避免把注释文本当代码）足够，且方向是"多报"不会"漏报"。
     *
     * @param code 已 strip 的一行源码
     * @return 去掉行尾注释后的代码部分
     */
    private static String stripTrailingLineComment(String code) {
        char quote = 0;
        for (int i = 0; i < code.length() - 1; i++) {
            char c = code.charAt(i);
            if (quote != 0) {
                if (c == '\\') {
                    i++; // 跳过转义字符
                } else if (c == quote) {
                    quote = 0;
                }
                continue;
            }
            if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '/' && code.charAt(i + 1) == '/') {
                return code.substring(0, i);
            }
        }
        return code;
    }

    /**
     * 自检：证明“扫描在读东西、也认得出东西”。缺了这条，路径写错会让其余规则
     * 全部以“零命中”的名义通过。
     */
    @Test
    void scannerActuallyReadsCode() throws IOException {
        assertFalse(hits("class ").isEmpty(),
                "连 `class ` 都扫不到，说明扫描逻辑失效 —— 而不是代码干净（其余规则此刻都是假绿）");
        assertFalse(hits("TruncateService.safeCut").isEmpty(),
                "全仓已无 safeCut 调用？那展示截断规则的保护范围也是空的");
    }

    /** 规则本身的正反两向自测：不过宽（不报出口）、不过窄（能抓裸 substring 截断）。 */
    @Test
    void displayTruncationRuleIsNeitherTooWideNorTooNarrow() {
        assertFalse(DISPLAY_TRUNCATION.test(
                        "return line.length() > 200 ? TruncateService.safeCut(line, 200) + \"…\" : line;"),
                "规则过宽：把单一出口的正确写法判成了违规");
        assertTrue(DISPLAY_TRUNCATION.test(
                        "return line.length() > 200 ? line.substring(0, 200) + \"…\" : line;"),
                "规则过窄：旧的裸 substring 截断形态没被抓到");
        assertTrue(DISPLAY_TRUNCATION.test(
                        "return value.substring(0, MAX) + \"\\n[truncated]\";"),
                "规则过窄：带 [truncated] 标记的裸截断没被抓到");

        // R548(P2)：旧谓词只认**恰好是 "…" 的字面量**，而真实标注都是长串 ——
        // 下面两条是实测漏掉的存量形态，必须被新谓词抓住，否则规则等于没修。
        assertTrue(DISPLAY_TRUNCATION.test(
                        "String cmdDisplay = command.length() > 50 ? command.substring(0, 50) + \"...\" : command;"),
                "规则过窄：ASCII 省略号的裸截断（BashTool 存量形态）没被抓到");
        assertTrue(DISPLAY_TRUNCATION.test(
                        "output = output.substring(0, maxChars) + \"\\n…(超长已截断;\" + hint;"),
                "规则过窄：省略号带中文标注的裸截断（WebFetchTool 存量形态）没被抓到");

        // 反向：行尾注释里的举例不算代码（ProxySettings 的误报形态）
        assertFalse(DISPLAY_TRUNCATION.test(
                        "String rest = body.substring(at); // \"@host:port...\"(保守起见,原样返回)"),
                "规则过宽：把行尾注释里举例的文本判成了违规");
    }

    @Test
    void noNonAtomicJsonWrite() throws IOException {
        // Jackson 的 writeValue(File) 是原地截断写，中途失败留半截 JSON；本仓已把这些文件的半截
        // 形态判定为"该层/该检查点不存在"(deny 静默消失、检查点不可恢复 = fail-open)。
        // R541 收了 settings 与信任台账，R546 收了 Checkpoints manifest —— 此规则保证不再有第五处。
        assertClean(hits("writeValue("),
                "禁止 writeValue(File) 这类非原子 JSON 写；请用 PathSafety.atomicReplace("
                        + "先把内容 writeValueAsString 成字符串，再原子移动)");
    }

    @Test
    void noFixedTempSiblingName() throws IOException {
        // R523/R541/R544/R546 反复踩过：固定 <目标>.tmp 会被并发或跨进程互相覆盖，
        // 还可能把别人正在写的半截临时文件移成正式文件（或反过来被 cleanup 删掉）。
        assertClean(hits(" + \".tmp\""),
                "禁止拼接固定 .tmp 临时名；请用 PathSafety.uniqueTempSibling 或 atomicReplace");
    }

    @Test
    void noRawDisplayTruncation() throws IOException {
        // 按 char 下标截断会把代理对劈成半个(实测 canEncode=false)，而这类文本会进终端、进 notice、
        // 甚至作为摘要输入发给模型。B 批先修的 safeCut，这条规则负责覆盖后来新写的展示文本；
        // 谓词定义与它的正反自测见 DISPLAY_TRUNCATION 常量、
        // displayTruncationRuleIsNeitherTooWideNorTooNarrow。
        //
        // 命中的两种形态各有出口：**截前缀**（substring(0, N) + 省略号）走 TruncateService.safeCut，
        // **留后缀**（省略号 + substring(len - N)）走 TruncateService.safeTail —— 后者切点落在代理对
        // 中间时会在开头留下半个低位代理。本规则首次跑就是靠这条抓到 TestsPassValidator.tail。
        assertClean(hitsWhere(DISPLAY_TRUNCATION),
                "展示/发送用文本截断不得裸用 substring：截前缀走 TruncateService.safeCut，"
                        + "留后缀走 TruncateService.safeTail（都不拆代理对）");
    }

    @Test
    void noDefaultCharsetForProcessOutput() throws IOException {
        // JDK 18+ 的 defaultCharset 恒 UTF-8，而中文 Windows 控制台子进程按 OEM 代码页输出；
        // ShellRunner.outputCharset() 就是为此存在（R546 收掉 TestsPassValidator 的最后一处）。
        assertClean(hits("Charset.defaultCharset()"),
                "解读子进程/平台输出不得用 Charset.defaultCharset()；请用 ShellRunner.outputCharset()");
    }

    private static void assertClean(List<String> hits, String guidance) {
        assertTrue(hits.isEmpty(),
                "绕过了单一出口纪律，应改为规定写法。\n应走: " + guidance + "\n命中: " + hits);
    }
}
