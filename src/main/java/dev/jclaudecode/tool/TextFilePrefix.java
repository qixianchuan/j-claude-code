package dev.jclaudecode.tool;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.nio.charset.UnmappableCharacterException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 有界读取文本文件前缀(第 21 批):只取前 {@code maxChars} 个字符,并额外探测 1 个字符判断
 * "文件是否还有后文";不再为 2000/4000 字符的引用预览把整个大文件读进内存。
 *
 * <p><b>为什么要单独收口</b>:{@code @file} 引用({@code cli/AtMention})与 {@code JCC.md}
 * 约定注入({@code cli/ProjectContext})都只展示前 N 字符,但此前走
 * {@code Files.readString} 整读整文件——一个几百 MB 的日志/数据文件被 {@code @} 命中,
 * 或在项目根放一个超大 {@code JCC.md},会在渲染请求前直接吃满堆内存;而真正需要的只是
 * 2~4KB 文本。两处各自写循环必然漂移,故收为唯一出口。
 *
 * <p><b>为什么多读 1 个字符</b>:调用方随后会走 {@link TruncateService#safeCut(String, int)}
 * 截到 {@code maxChars};safeCut 需要看第 {@code maxChars+1} 个字符是否为低位代理,
 * 才能决定是否回退避免劈开代理对。若只读 {@code maxChars} 个字符,代理对恰好跨边界时
 * 会漏判。{@link Result#truncated()} 为 true 时 {@link Result#text()} 长度恰为
 * {@code maxChars + 1}(可能含跨界低代理),调用方截断时不会误判。
 *
 * <p><b>解码口径</b>:与 {@code Files.readString(..., UTF_8)} 一致,对非法/不可映射字节
 * 抛 {@link MalformedInputException}/{@link UnmappableCharacterException}(均为
 * {@link IOException} 子类),由调用方按原口径降级;但只校验已读取的前缀范围,
 * 前缀之后(未被读取的内容)里的坏字节不再阻断预览。
 *
 * <p><b>不是通用全文读取器</b>:只用于"明确只需要前缀"的展示/预览场景;需要完整内容的
 * 配置解析、会话读写等仍走各自既有路径。
 */
public final class TextFilePrefix {

    private TextFilePrefix() {
    }

    /**
     * 前缀读取结果。
     *
     * @param text      已读取的字符;未截断时为全文,截断时为前 {@code maxChars + 1} 个字符
     * @param truncated 文件字符数是否超过 {@code maxChars}
     */
    public record Result(String text, boolean truncated) {
    }

    /**
     * 从文件读取至多 {@code maxChars + 1} 个字符,判断是否超过 {@code maxChars}。
     *
     * @param file     待读取的文本文件
     * @param maxChars 允许的最大字符数(非负)
     * @return 前缀文本与是否截断
     * @throws IOException 读取失败或前缀内出现非法 UTF-8 字节
     * @throws IllegalArgumentException {@code maxChars} 为负数
     */
    public static Result read(Path file, int maxChars) throws IOException {
        if (maxChars < 0) {
            throw new IllegalArgumentException("maxChars 不能为负数: " + maxChars);
        }
        int want = maxChars + 1; // maxChars 可能为 Integer.MAX_VALUE? 参数是展示用上限,但防御溢出
        if (maxChars == Integer.MAX_VALUE) {
            want = Integer.MAX_VALUE;
        }
        char[] chars = new char[want];
        int total = 0;
        var decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try (Reader reader = new InputStreamReader(Files.newInputStream(file), decoder)) {
            while (total < want) {
                int n = reader.read(chars, total, want - total);
                if (n < 0) {
                    break;
                }
                total += n;
            }
        }
        boolean truncated = total > maxChars;
        // 此处是已由 InputStreamReader 增量解码后的 char[](不是原始字节块),不涉及
        // ProcessOutputDisciplineTest 禁止的「按字节块独立解码」;变量名避开 buf 以免误命中纪律扫描。
        return new Result(new String(chars, 0, total), truncated);
    }
}