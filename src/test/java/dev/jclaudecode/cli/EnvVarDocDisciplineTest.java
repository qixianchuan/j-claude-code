package dev.jclaudecode.cli;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 环境变量清单纪律(第 5 批 A 路)：{@code docs/notes/41-env清单.md} 的「当前权威清单」
 * 必须与 {@code src/main/java} 实读的键<b>双向一致</b>。
 *
 * <p><b>为什么要机制化</b>：{@code 41-env清单.md} 原先自称"完整清单"，实为 2026-09-07 的
 * 12 变量历史快照；README / USAGE / .env.example 各自维护一份、口径互不相同，
 * 4A 审计(D3-2)在 README 表里点出十余处漏项。文档靠人同步必然再次漂移 ——
 * 本测试把"源码新增或删除一个环境变量键，清单必须跟着动"变成 CI 上拦得住的规则：
 * <ul>
 *   <li><b>源码有、清单无</b> → 红：新写了 {@code System.getenv("JCC_FOO")} 却没登记；</li>
 *   <li><b>清单有、源码无</b> → 红：删了读取却留着僵尸条目(或把手误写进清单)。</li>
 * </ul>
 *
 * <p><b>抽取口径(宁窄勿宽，与 {@link SingleExitDisciplineTest} /
 * {@link PathBoundaryDisciplineTest} 同款取舍)</b>：按行取字符串字面量，
 * 只认"本工具自有前缀 + 少量显式标准名"：{@code JCC_*} / {@code ANTHROPIC_*} /
 * {@code OPENAI_*}，以及跨工具约定的 {@code NO_COLOR} 与 6 个代理兼容名
 * ({@code HTTPS_PROXY}/{@code https_proxy}/{@code HTTP_PROXY}/{@code http_proxy}/
 * {@code NO_PROXY}/{@code no_proxy})。整行注释跳过、行尾 {@code //} 注释剥除 ——
 * 所以注释里举例的名字不算键。无参 {@code System.getenv()}、shell 脚本变量、
 * 系统/JVM 标准变量由 {@link #EXEMPT} 显式登记，不靠放宽正则去猜。
 *
 * <p><b>已知局限</b>：按行判定，不跨行识别；把变量名拆成 {@code "JCC_" + "FOO"} 会漏。
 * 真发生时请同步更新抽取正则，而不是删测试。
 */
class EnvVarDocDisciplineTest {

    private static final Path MAIN = Path.of("src", "main", "java");
    private static final Path DOC = Path.of("docs", "notes", "41-env清单.md");
    /** 「当前权威清单」章节标题：历史快照段保留不删，本测试只认这个新章节。 */
    private static final String DOC_HEADING = "## 当前权威清单";

    /**
     * 环境变量键的字符串字面量。
     *
     * <p>前缀组覆盖本工具自有键；后面几项是"非自有前缀但确实被源码读取"的显式标准名
     * ({@code NO_COLOR} 见 tui/Tui.java，代理兼容名见 net/ProxySettings.firstNonBlank)。
     * 只列"确有其键"的形态，不列 {@code "JCC_"} 这种前缀常量 —— 它不是键。
     */
    private static final Pattern ENV_KEY = Pattern.compile(
            "\"((?:JCC|ANTHROPIC|OPENAI)_[A-Z0-9_]+"
                    + "|NO_COLOR|HTTPS?_PROXY|https?_proxy|NO_PROXY|no_proxy)\"");

    /**
     * 免比对登记：双向差集里要剔除的键，外加"约定形态"的显式登记。
     *
     * <p>前两类是<b>真豁免</b>(会出现在某一侧集合里)；后两类是<b>约定登记</b>
     * (源码扫描与清单都不会产出这个名字，写在这里是为了让"这类形态不产生键"
     * 成为可复核的明文，而不是靠维护者脑补)。逐项理由如下，新增前请先判性质，
     * 不要为了消红把无关名字塞进来 —— 那会让它慢慢变成免检名单。
     */
    private static final Set<String> EXEMPT = Set.of(
            // ① 无参 getenv：System.getenv() 返回整表，不产生任何具体键。
            //    fromEnvMap / readTimeout / promptCacheEnabled / usesMaxCompletionTokens
            //    这些"整表入参"方法不是缺键，登记为约定形态以免误判成漏登记。
            "System.getenv()",
            // ② shell 脚本变量：由 scripts/pre-push-check.sh、scripts/pitest.sh 读取，
            //    不在 src/main/java，源码键集合不含；权威清单作为单一来源收录它们，
            //    需从"清单有、源码无"一侧豁免。
            "JCC_SKIP_PREPUSH", "JCC_PREPUSH_REF", "JCC_CHECK_TAG", "JCC_MVN_CMD",
            // ③ 系统 / JVM 标准变量：由运行环境或 JVM 提供，非本工具定义的环境变量键。
            //    JccPaths 以 user.home 作 JCC_HOME 回落、McpProcessEnv 让子进程继承
            //    PATH / HOME / TEMP —— 抽取器按"自有前缀 + 显式标准名"口径不产出它们，
            //    登记在此显式说明归属，防止被当成"源码读了却没登记"。
            "user.home", "HOME", "PATH", "TEMP"
    );

    private static List<Path> sources;

    @BeforeAll
    static void loadSources() throws IOException {
        // fail-fast：本测试按仓库根相对路径取源码与文档。换模块运行 / IDE 改了工作目录时，
        // Files.walk 会扫到 0 个文件、docKeys 会读到空集，两侧比对都会以"零命中"通过 ——
        // 这是纪律测试最危险的失效模式(比没测试更糟：它让人以为纪律在被守着)。
        assertTrue(Files.isDirectory(MAIN),
                "扫描根不存在，纪律扫描等于没测: " + MAIN.toAbsolutePath() + " —— 本测试须在仓库根运行");
        assertTrue(Files.isRegularFile(DOC),
                "权威清单文件不存在: " + DOC.toAbsolutePath() + " —— 本测试须在仓库根运行");
        try (Stream<Path> walk = Files.walk(MAIN)) {
            sources = walk.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".java"))
                    .toList();
        }
        assertTrue(sources.size() > 50,
                "只扫到 " + sources.size() + " 个源文件，不像全仓 —— 扫描根路径可能错了");
    }

    /** 从 src/main/java 抽环境变量键集合(非注释行、剥行尾注释)。 */
    private static Set<String> sourceKeys() throws IOException {
        Set<String> out = new TreeSet<>();
        for (Path p : sources) {
            for (String line : Files.readAllLines(p, StandardCharsets.UTF_8)) {
                String code = line.strip();
                if (code.startsWith("//") || code.startsWith("*") || code.startsWith("/*")) {
                    continue;
                }
                Matcher m = ENV_KEY.matcher(stripTrailingLineComment(code));
                while (m.find()) {
                    out.add(m.group(1));
                }
            }
        }
        return out;
    }

    /**
     * 解析「当前权威清单」章节里表格第一列的变量名。
     *
     * <p>只认该标题之后、下一个 {@code ## } 标题之前的表格行；历史快照段的表格因此
     * 不参与比对(第 4 批已标注"历史快照"，保留不删)。章节缺失时返回空集 ——
     * 主比对会精确报出全部源码键"清单无"，正是"先红"要的失败形态。
     */
    private static Set<String> docKeys() throws IOException {
        List<String> lines = Files.readAllLines(DOC, StandardCharsets.UTF_8);
        int start = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).strip().equals(DOC_HEADING)) {
                start = i;
                break;
            }
        }
        if (start < 0) {
            return Set.of();
        }
        Set<String> out = new TreeSet<>();
        for (int i = start + 1; i < lines.size(); i++) {
            String row = lines.get(i).strip();
            if (row.startsWith("## ")) {
                break;
            }
            if (!row.startsWith("|")) {
                continue;
            }
            String[] cells = row.split("\\|", -1);
            if (cells.length < 2) {
                continue;
            }
            // 第一列去掉反引号；表头(变量)与分隔行(---)不匹配下面的键名形态，自然被跳过
            String key = cells[1].replace("`", "").strip();
            if (key.matches("[A-Za-z][A-Za-z0-9_]*")) {
                out.add(key);
            }
        }
        return out;
    }

    /** 剥掉行尾 // 注释(引号内的 // 不算)，避免注释里举例的名字被当成真键。 */
    private static String stripTrailingLineComment(String code) {
        char quote = 0;
        for (int i = 0; i < code.length() - 1; i++) {
            char c = code.charAt(i);
            if (quote != 0) {
                if (c == '\\') {
                    i++;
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

    /** 自检：证明扫描器真在读、也认得出目标字面量(否则其余断言都是"零命中"式假绿)。 */
    @Test
    void scannerActuallyFindsEnvKeys() throws IOException {
        Set<String> keys = sourceKeys();
        assertTrue(keys.contains("JCC_PROVIDER"), "连 JCC_PROVIDER 都抽不到，扫描逻辑失效");
        assertTrue(keys.contains("ANTHROPIC_API_KEY"), "厂商前缀键没抽到，抽取正则过窄");
        assertTrue(keys.contains("NO_COLOR"), "显式标准名 NO_COLOR 没抽到");
        assertTrue(keys.size() >= 50, "只抽到 " + keys.size() + " 个键，扫描根可能错了");
    }

    /** 自检：权威章节必须存在且非空；否则 docKeys() 恒为空集，双向比对形同虚设。 */
    @Test
    void authoritativeSectionExists() throws IOException {
        assertTrue(Files.readAllLines(DOC, StandardCharsets.UTF_8).stream()
                        .anyMatch(l -> l.strip().equals(DOC_HEADING)),
                "找不到「当前权威清单」章节 —— 请先在 41-env清单.md 建立权威表格");
        assertTrue(docKeys().size() >= 55,
                "权威章节只解析出 " + docKeys().size() + " 个键，表格可能写错或漏行");
    }

    /**
     * 核心纪律：源码键集合与权威清单表格双向一致。
     *
     * <p>命中时不要放宽正则或删测试：源码有清单无 → 补登记；清单有源码无 → 删僵尸条目，
     * 确属 shell/系统约定的 → 在 {@link #EXEMPT} 登记并写明理由。
     */
    @Test
    void sourceAndDocAreInSync() throws IOException {
        Set<String> source = sourceKeys();
        Set<String> doc = docKeys();

        Set<String> missingInDoc = new TreeSet<>(source);
        missingInDoc.removeAll(doc);
        missingInDoc.removeAll(EXEMPT);
        assertEquals(Set.of(), missingInDoc,
                "源码有、清单无：这些键在 src/main/java 被读取，却没登记进「当前权威清单」。"
                        + "\n请在 docs/notes/41-env清单.md 的当前权威清单表格补行(变量 | 读取位置 | 说明 | 默认值)。"
                        + "\n缺失变量: " + missingInDoc);

        Set<String> staleInDoc = new TreeSet<>(doc);
        staleInDoc.removeAll(source);
        staleInDoc.removeAll(EXEMPT);
        assertEquals(Set.of(), staleInDoc,
                "清单有、源码无：这些条目在权威清单里，但 src/main/java 已不再读取。"
                        + "\n请删僵尸条目，或确属 shell/系统约定则在 EnvVarDocDisciplineTest.EXEMPT 登记理由。"
                        + "\n多余变量: " + staleInDoc);
    }
}
