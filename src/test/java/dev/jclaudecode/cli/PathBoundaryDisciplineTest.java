package dev.jclaudecode.cli;

import org.junit.jupiter.api.BeforeAll;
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
 * 边界判定纪律扫描（R547）：凡"判断某个路径在不在 cwd/base 之内"的地方，必须走
 * {@link dev.jclaudecode.tool.PathSafety#isInside}，不得裸用词法 {@code startsWith}。
 *
 * <p><b>为什么需要这条</b>：这个坑在本仓被踩了<b>三次</b>，每次都是"修了一处、没扩散成机制"：
 * <ol>
 *   <li>R521 发现 junction 让 {@code Files.walk} 下钻（notes/430）→ 修了 walk 那一条；</li>
 *   <li>R544 发现 {@code @} 展开用 normalize 不判包含（越界读）→ 补了 {@code startsWith(root)}，</li>
 *   <li>R547 复核发现上面那版是<b>词法</b>比较，junction 照样穿过去 —— 同一个洞换了个形态。</li>
 * </ol>
 * 三次的根因都是同一句话：{@code startsWith} 比的是<b>字符串前缀</b>，而"在不在目录内"问的是
 * <b>真实路径归属</b>。链接（symlink / junction）让两者不等价。
 *
 * <p><b>为什么必须机制化而不是再修一次</b>：R547 复核时全仓扫出 6 处词法 {@code startsWith}，
 * 逐个判性质（3 处真缺陷、1 处存疑、2 处无害）—— 这个判断过程无法自动化，但"还没人判过"
 * 这件事可以自动化。本规则的价值不是"抓已判过的"，而是<b>让新写的第 7 处无法悄悄溜进来</b>。
 *
 * <p><b>已知局限</b>（与 {@link SingleExitDisciplineTest} 同款取舍，宁窄勿宽）：按行判定，
 * 注释行跳过；不跨行识别。命中后需要人判性质 —— 无害形态请就地加
 * {@code // isInside-exempt: 理由} 并在本类 {@link #EXEMPT} 登记，而不是放宽规则。
 */
class PathBoundaryDisciplineTest {

    private static final Path MAIN = Path.of("src", "main", "java");

    /**
     * 允许保留词法判定的位置：<b>每一项都必须有"这里用词法无害"的论证</b>。
     *
     * <p><b>R548(P2)：豁免键从"文件:行"改成"文件 + 规范化代码片段"</b>。原先钉行号，
     * 设计意图是"行号一动就要重审"，方向对，但**代价在别的文件头上**：本次在
     * {@code PermissionGate} 里加了几十行，该文件的豁免项 {@code :999} 就漂到 {@code :1087}，
     * 于是 {@code noUnguardedLexicalBoundaryCheck} 报"发现未豁免的词法边界判定" ——
     * 错误信息指向"你新写了违规代码"，而真实原因是"豁免表的行号过期了"。
     * 排查方向被带偏一次，就足以让下一个人把整条豁免删掉换个安静。
     *
     * <p>键改成"文件 + 该行规范化后的代码"仍然满足"实现变了要重审"：
     * 只要那一行**代码本身**改动（不只是移位），键就失配、测试仍会红；
     * 而纯粹的行号漂移不再产生假红。真正要守的性质（"这行不是 isInside"）不变。
     */
    private static final List<String> EXEMPT = List.of(
            // ── isInside 自己：它就是那条出口，这两行是它的实现（净判据仍是 toRealPath）
            // 退化分支：路径上不存在任何已存在祖先 —— 此时没有任何东西可 realpath。
            "tool/PathSafety.java|return normalized.startsWith(root);",
            // 正常分支：比对的两个操作数**都已经过 toRealPath**，词法比较作用在真实路径上，
            // 正是本规则要求的做法（断言"真实路径 A 是真实路径 B 的前缀"）。
            "tool/PathSafety.java|return anchor.toRealPath().startsWith(root.toRealPath());",
            // 只用于**扩展候选写法**（把绝对路径转成相对写法供规则匹配）；真正的越界裁决
            // 仍由工具内部的 isInside 做。放宽这里只是让更多写法能命中规则，不会放行越界。
            "tool/PermissionGate.java|if (abs.startsWith(base)) {",
            // 子目录约定注入口：越界的最坏后果是"少注入一段提示词"，不泄露内容（方向保守）。
            // 且它的下一步是沿 getParent() 上溯并以 equals(root) 收口，不依赖本判断的正确性。
            "cli/ProjectContext.java|if (!normalized.startsWith(root) || normalized.equals(root)) {",
            // /export：目标路径来自**用户输入**（不是模型），是显式发起的归档动作，威胁模型与
            // @ 展开不同。保留词法判定以维持"用户写的相对路径按字面理解"的直觉。
            // 若将来 /export 支持模型构造路径，必须改回 isInside —— 该「§6 待定项」已由批次1 §4 判定收口
            // (有意识取舍、代码不动)，当前状态见 docs/OPEN-ITEMS.md §3.4。
            "cli/Cli.java|if (Path.of(name).isAbsolute() || !target.startsWith(cwdAbs)) {");

    private static List<Path> sources;

    @BeforeAll
    static void loadSources() throws IOException {
        assertTrue(Files.isDirectory(MAIN),
                "扫描根不存在，边界纪律等于没测: " + MAIN.toAbsolutePath() + " —— 本测试须在仓库根运行");
        try (Stream<Path> walk = Files.walk(MAIN)) {
            sources = walk.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".java"))
                    .toList();
        }
        assertTrue(sources.size() > 50,
                "只扫到 " + sources.size() + " 个源文件，不像全仓 —— 扫描根可能错了");
    }

    /**
     * 逐行找"词法边界判定"形态，返回 {@code 相对路径|规范化代码}（R548 起不再带行号）。
     *
     * <p>键里不含行号是刻意的：行号漂移会让无关改动触发假红（见 {@link #EXEMPT} 的类注释）。
     * 代码片段用 {@code strip()} 规范化，保证缩进变化不影响命中。
     */
    private static List<String> boundaryCandidates() throws IOException {
        List<String> out = new ArrayList<>();
        for (Path p : sources) {
            List<String> lines = Files.readAllLines(p, StandardCharsets.UTF_8);
            String rel = MAIN.relativize(p).toString().replace('\\', '/');
            // 去掉 dev/jclaudecode/ 前缀，让登记的 key 与包名一致（形如 tool/PathSafety.java）
            int idx = rel.indexOf("dev/jclaudecode/");
            if (idx >= 0) {
                rel = rel.substring(idx + "dev/jclaudecode/".length());
            }
            for (int i = 0; i < lines.size(); i++) {
                String code = lines.get(i).strip();
                if (code.startsWith("//") || code.startsWith("*") || code.startsWith("/*")) {
                    continue;
                }
                // 形态：X.startsWith( 里出现 root/cwd/base/dir —— 即"判是否在某根之内"
                if (code.contains(".startsWith(")
                        && (code.contains("root") || code.contains("cwd") || code.contains("base")
                            || code.contains("Base") || code.contains("Root") || code.contains("Cwd"))) {
                    out.add(rel + "|" + code);
                }
            }
        }
        return out;
    }

    /** 自检：证明扫描器真在读、也真认得出目标形态（否则其余断言都是"零命中"式假绿）。 */
    @Test
    void scannerActuallyFindsThePattern() throws IOException {
        assertTrue(boundaryCandidates().toString().contains("startsWith"),
                "扫描器连目标形态都认不出 —— 本类其余断言此刻都是假绿");
    }

    /**
     * 未豁免的词法边界判定必须为零。
     *
     * <p>命中时请先判性质：真越界 → 改 {@code PathSafety.isInside}；确认无害 → 在
     * {@link #EXEMPT} 登记并就地写清"为什么这里词法无害"，<b>不要</b>为了消红而放宽规则。
     */
    @Test
    void noUnguardedLexicalBoundaryCheck() throws IOException {
        List<String> unguarded = new ArrayList<>();
        for (String hit : boundaryCandidates()) {
            boolean exempt = EXEMPT.stream().anyMatch(hit::equals);
            if (!exempt) {
                unguarded.add(hit);
            }
        }
        assertTrue(unguarded.isEmpty(),
                "发现未豁免的词法边界判定。startsWith 比的是**字符串前缀**，"
                        + "而\"在不在目录内\"问的是**真实路径归属**；symlink/junction 让两者不等价"
                        + "（R521 / R544 / R547 三次都栽在这上面）。\n"
                        + "应改为: PathSafety.isInside(root, target)\n"
                        + "若确认此处词法无害，请在 PathBoundaryDisciplineTest.EXEMPT 登记并写明理由。\n"
                        + "命中: " + unguarded);
    }
}
