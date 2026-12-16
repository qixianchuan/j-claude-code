package dev.jclaudecode.net;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 8 批零豁免纪律扫描:有界读取<b>只能有一个字节级实现</b>。
 *
 * <p><b>为什么要机制化</b>:第 7 批附录 B 发现 3 实测项目里同时存在 6 份
 * "限量读流"的平行实现 —— 修溢出钳位只修了其中一份,新加的
 * {@code BoundedBodyHandlers.readBounded} 反而成了第 6 份(且生产零调用)。
 * 这类问题<b>无法靠"下次记得"解决</b>:同一件事散成六张表时,任何一条修复都只覆盖
 * 1/6。第 8 批把它们统一到 {@link BoundedReads},本测试负责让第 7 份无法悄悄溜进来。
 *
 * <p><b>零豁免</b>:与 {@code PathBoundaryDisciplineTest} 不同,这里不设豁免表 ——
 * 四条规则都是"唯一实现 / 唯一出口"型,出现第二处即为设计回退,没有需要人工判性质的
 * 灰色地带。确实需要新语义时,请扩展 {@link BoundedReads},而不是放宽本扫描。
 *
 * <p><b>已知局限</b>(与既有纪律测试同款取舍):按行判定,注释行跳过,不跨行识别。
 */
class BoundedReadsDisciplineTest {

    private static final Path MAIN = Path.of("src", "main", "java");

    /** 唯一允许出现 {@code readNBytes(} 生产代码的文件。 */
    private static final String SINGLE_READER = "net/BoundedReads.java";

    private static final Pattern PRIVATE_BOUNDED_READER = Pattern.compile(
            "private\\s+static\\s+[^;{]*\\b(readLimited|readLimitedText|readCapped|readBounded)\\s*\\(");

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

    private static String relative(Path p) {
        String rel = MAIN.relativize(p).toString().replace('\\', '/');
        // 与 PathBoundaryDisciplineTest 的键口径一致:去掉包前缀,形如 net/BoundedReads.java
        int idx = rel.indexOf("dev/jclaudecode/");
        return idx >= 0 ? rel.substring(idx + "dev/jclaudecode/".length()) : rel;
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

    /**
     * 自检:证明扫描器真在读、也真认得出目标形态,否则其余三条断言都是"零命中式假绿"。
     * 沿用 {@code PathBoundaryDisciplineTest.scannerActuallyFindsThePattern} 的做法。
     */
    @Test
    void scannerActuallyFindsTheTargets() throws IOException {
        int readNBytesHits = 0;
        int boundedExitHits = 0;
        for (Path p : sources) {
            for (String line : codeLines(p)) {
                if (line.contains("readNBytes(")) {
                    readNBytesHits++;
                }
                // 第 13 批(§2.22):ofString 形态已从生产代码清零,自检目标改为带时间界的
                // 两个出口(sendAndRead / readStringWithIdleTimeout)。
                if (line.contains("BoundedBodyHandlers.sendAndRead(")
                        || line.contains("BoundedBodyHandlers.readStringWithIdleTimeout(")) {
                    boundedExitHits++;
                }
            }
        }
        assertTrue(readNBytesHits >= 1,
                "扫描器连唯一实现里的 readNBytes 都找不到 —— 其余断言此刻全是假绿");
        assertTrue(boundedExitHits >= 3,
                "扫描器找不到生产侧的有界出口调用(sendAndRead/readStringWithIdleTimeout),"
                        + "扫描根或模式可能错了: " + boundedExitHits);
    }

    @Test
    void onlyOneByteLevelBoundedReadImplementation() throws IOException {
        List<String> offenders = new ArrayList<>();
        for (Path p : sources) {
            String rel = relative(p);
            if (rel.equals(SINGLE_READER)) {
                continue;
            }
            for (String line : codeLines(p)) {
                if (line.contains("readNBytes(")) {
                    offenders.add(rel + " | " + line);
                }
            }
        }
        assertTrue(offenders.isEmpty(),
                "字节级有界读取只允许出现在 " + SINGLE_READER
                        + ",禁止就地复制 readNBytes 循环(改语义请扩展 BoundedReads):\n  "
                        + String.join("\n  ", offenders));
    }

    @Test
    void noPrivateBoundedReaderMethodsRemain() throws IOException {
        List<String> offenders = new ArrayList<>();
        for (Path p : sources) {
            for (String line : codeLines(p)) {
                Matcher m = PRIVATE_BOUNDED_READER.matcher(line);
                if (m.find()) {
                    offenders.add(relative(p) + " | " + line);
                }
            }
        }
        assertTrue(offenders.isEmpty(),
                "不得再出现 private static readLimited/readLimitedText/readCapped/readBounded:"
                        + "\n  " + String.join("\n  ", offenders));
    }

    @Test
    void noUnboundedStringBodyHandlerInProduction() throws IOException {
        List<String> offenders = new ArrayList<>();
        for (Path p : sources) {
            for (String line : codeLines(p)) {
                // 精确限定 HttpResponse.BodyHandlers.ofString(...) —— 不会误伤
                // dev.jclaudecode.net.BoundedBodyHandlers.ofString()。
                if (line.contains("HttpResponse.BodyHandlers.ofString(")) {
                    offenders.add(relative(p) + " | " + line);
                }
            }
        }
        assertTrue(offenders.isEmpty(),
                "HTTP 响应体必须走有界出口 BoundedBodyHandlers.sendAndRead / readStringWithIdleTimeout"
                        + "(或显式 ofInputStream + 关流),裸 ofString 会全量入堆:"
                        + "\n  " + String.join("\n  ", offenders));
    }

    @Test
    void noProductionUseOfUntimedOfStringBodyHandler() throws IOException {
        // 第 13 批(OPEN-ITEMS §2.22):ofString 形态把响应体读取封在 send 内 —— 只有字节上限、
        // 没有时间界(HttpRequest.timeout 只保护到响应头),对端发完头后停住不发完 body 即无限阻塞。
        // 生产代码自本批起零调用;需要「发送 + 读体」请走 BoundedBodyHandlers.sendAndRead。
        List<String> offenders = new ArrayList<>();
        for (Path p : sources) {
            for (String line : codeLines(p)) {
                if (line.contains("BoundedBodyHandlers.ofString(")) {
                    offenders.add(relative(p) + " | " + line);
                }
            }
        }
        assertTrue(offenders.isEmpty(),
                "生产代码不得再用 BoundedBodyHandlers.ofString(BodyHandler 形态没有时间界);"
                        + "请改走 BoundedBodyHandlers.sendAndRead / readStringWithIdleTimeout:"
                        + "\n  " + String.join("\n  ", offenders));
    }

    @Test
    void sseBodyIsNotSplitIntoASecondFullSizeArray() throws IOException {
        List<String> offenders = new ArrayList<>();
        for (Path p : sources) {
            for (String line : codeLines(p)) {
                if (line.contains("sseBody.split(")) {
                    offenders.add(relative(p) + " | " + line);
                }
            }
        }
        assertTrue(offenders.isEmpty(),
                "POST SSE 响应体不得再 split(...,-1) 复制等大 String[];请走逐行迭代:"
                        + "\n  " + String.join("\n  ", offenders));
    }
}
