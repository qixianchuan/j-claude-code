package dev.jclaudecode.tool;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 14 批零豁免纪律扫描（OPEN-ITEMS §2.23）：子进程输出不得再按字节块各自
 * {@code new String(buf, 0, n, charset)} 独立解码 —— 多字节字符恰好跨块边界时会被劈成
 * 两半、各自解成替换符 U+FFFD（R520/notes/429 在 {@code BashTool} 修过，另外三处漏网）。
 *
 * <p>解码必须走 {@link ProcessOutputDrain}（内部 {@code InputStreamReader} 增量解码 +
 * 有界缓冲）；本测试同时自检三处调用点确实已接上（Hooks×2 + Cli + TestsPassValidator）。
 */
class ProcessOutputDisciplineTest {

    private static final Path MAIN = Path.of("src", "main", "java");

    private static List<Path> sources;

    @BeforeAll
    static void loadSources() throws IOException {
        assertTrue(Files.isDirectory(MAIN),
                "扫描根不存在,纪律等于没测: " + MAIN.toAbsolutePath() + " —— 本测试须在仓库根运行");
        try (Stream<Path> walk = Files.walk(MAIN)) {
            sources = walk.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".java"))
                    .toList();
        }
        assertTrue(sources.size() > 50,
                "只扫到 " + sources.size() + " 个源文件,不像全仓 —— 扫描根可能错了");
    }

    /** 注释行(整行 //、Javadoc 的 * 开头、块注释)不参与判定。 */
    private static boolean isComment(String trimmed) {
        return trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("/*");
    }

    private static List<String> codeLines(Path p) throws IOException {
        List<String> out = new ArrayList<>();
        int n = 0;
        for (String line : Files.readAllLines(p)) {
            n++;
            String t = line.strip();
            if (t.isEmpty() || isComment(t)) {
                continue;
            }
            out.add(n + ": " + t);
        }
        return out;
    }

    @Test
    void scannerActuallyFindsTheWiredCaptures() throws IOException {
        int headUses = 0;
        int tailUses = 0;
        for (Path p : sources) {
            for (String line : codeLines(p)) {
                if (line.contains("ProcessOutputDrain.Head(")) {
                    headUses++;
                }
                if (line.contains("ProcessOutputDrain.Tail(")) {
                    tailUses++;
                }
            }
        }
        assertTrue(headUses >= 3,
                "三处头部捕获调用点(Hooks stdout/stderr + Cli.runGit)必须接上 ProcessOutputDrain.Head,"
                        + "否则扫描器或接线有问题: " + headUses);
        assertTrue(tailUses >= 1,
                "TestsPassValidator 的尾部捕获必须接上 ProcessOutputDrain.Tail: " + tailUses);
    }

    @Test
    void noChunkedPerBlockStringDecodingOfProcessOutput() throws IOException {
        List<String> offenders = new ArrayList<>();
        for (Path p : sources) {
            for (String line : codeLines(p)) {
                // 旧写法:字节读缓冲 buf 按块独立解码。全仓应零命中,有新出口请走
                // ProcessOutputDrain(InputStreamReader 增量解码 + 有界缓冲)。
                if (line.contains("new String(buf,")) {
                    offenders.add(MAIN.relativize(p).toString().replace('\\', '/') + " | " + line);
                }
            }
        }
        assertTrue(offenders.isEmpty(),
                "子进程输出不得再按字节块独立解码(多字节字符跨块会劈成 U+FFFD);"
                        + "请用 ProcessOutputDrain.Head / Tail:\n  " + String.join("\n  ", offenders));
    }
}