package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.nio.charset.UnmappableCharacterException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Read 工具(FR-11 / ADR-003):读文件(可带行号窗)或列目录。
 * - 只读工具:路径在 cwd 内时权限门自动放行;
 * - 单文件内容上限约 1 MiB,超出截断并标注(FR-17);
 * - 超过 {@link #STREAMING_THRESHOLD_BYTES} 的文件改走逐行流式读(round 400):
 *   读够即停,堆占用与文件大小无关,不会因读大文件把进程 OOM 掉;
 * - offset/limit 同时给出时输出带行号的行窗(为后续 Edit 定位打底)。
 *
 * 越界策略与写工具不同:越界读不直接拒绝,而是走 {@code ctx.askPermission()}
 * 动态询问(headless 下回调为 null,等价于拒绝)—— 读仓库外的参考文件是合理诉求,
 * 应当给用户一次确认的机会。
 *
 * 协作:读取成功后向 {@link FileStateCache} 登记 (mtime, size),
 * 这是 Edit 的 read-before-write 所需的前置证据(ADR-003)。
 */
public final class ReadTool implements Tool {

    public static final String NAME = "Read";
    /** 单文件内容的字符上限;超限截断并标注,避免一个日志文件挤爆上下文(FR-17)。 */
    private static final long MAX_FILE_CHARS = 1_000_000;
    /**
     * 触发流式读取的文件大小阈值(round 400,闭合外部 review P1「1M 上限在全文载入后才生效」)。
     *
     * <p><b>为什么需要它</b>:{@code Files.readAllLines} 会把整个文件读成 {@code List<String>}
     * <u>之后</u>才轮到 {@link #MAX_FILE_CHARS} 生效——也就是说"1M 上限"保护不了内存。
     * 一个 2GB 的日志文件会先把进程的堆吃干,{@code readAllLines} 抛
     * {@link OutOfMemoryError};而 {@code AgentLoop.invokeTool} 只捕获
     * {@code InterruptedException} / {@code ToolException} / {@code IOException},
     * Error 会穿透上去炸掉整个进程。用户的观感是"让它读个文件,助手直接崩了"。
     *
     * <p>超过这个大小的文件改走逐行流式读(见 {@link #readLinesStreaming}),
     * 读到够用即停,堆占用与文件大小<u>无关</u>。阈值取 2 × 上限,保证小文件路径
     * (绝大多数情况)仍走一次性读,不给常规场景引入逐行 IO 的开销。
     */
    private static final long STREAMING_THRESHOLD_BYTES = MAX_FILE_CHARS * 2;
    /**
     * 流式读取时给头部与截断标注预留的字符数(round 400)。
     *
     * <p>正文预算取 {@code MAX_FILE_CHARS - STREAMING_HEADROOM_CHARS},这样拼装后的
     * 总长天然落在上限内,不必再二次裁切——也就不会出现"先按上限装满、再被裁掉一半"
     * 这种把中段内容悄悄丢掉的写法。
     */
    private static final long STREAMING_HEADROOM_CHARS = 200;
    /**
     * 流式读取的"还有更多内容"哨兵(round 400)。
     *
     * <p>以 identity 比较(不是 {@code equals}),只在本类内部流转,不可能与真实文件行混淆。
     */
    private static final String STOP_SENTINEL = new String("<jcc-read-stopped>");
    /** 列目录最多输出多少条目。 */
    private static final int MAX_DIR_ENTRIES = 200;

    /**
     * @return 本工具的契约:必填 {@code file_path},可选 {@code offset}(1 起)、{@code limit};
     *         readOnly=true、destructive=false
     */
    @Override
    public ToolSpec spec() {
        ObjectNode properties = JsonNodeFactory.instance.objectNode();
        ObjectNode path = properties.putObject("file_path");
        path.put("type", "string");
        path.put("description", "要读取的文件或目录路径(相对工作目录)");
        ObjectNode offset = properties.putObject("offset");
        offset.put("type", "integer");
        offset.put("description", "起始行号(1 起),可选;与 limit 同用时输出行号");
        ObjectNode limit = properties.putObject("limit");
        limit.put("type", "integer");
        limit.put("description", "最多读取行数,可选");

        ObjectNode parameters = JsonNodeFactory.instance.objectNode();
        parameters.put("type", "object");
        parameters.set("properties", properties);
        parameters.putArray("required").add("file_path");
        return new ToolSpec(NAME,
                "读取文件内容(可指定行窗)或列出目录条目;超大文件会被截断标注。",
                parameters, true, false);
    }

    /**
     * 读取文件内容(可带行窗)或列出目录条目。
     *
     * <p>前置条件:{@code file_path} 非空且解析得到的目标存在(普通文件或目录)。
     * 越界路径会先经 {@code ctx.askPermission()} 询问,被拒则抛 {@link ToolException}。
     *
     * <p>边界行为:
     * - 只有给了 {@code offset} 或 {@code limit} 才进入"带行号的行窗"模式,否则输出原文;
     * - 未给 limit 时按 {@code Long.MAX_VALUE} 处理,内部会夹紧到文件末尾(防止
     *   {@code offset + limit - 1} 溢出成负数而静默返回空内容);
     * - {@code offset} 超过总行数时输出"(起始行超出文件行数)"而不是空白;
     * - 内容超过 {@link #MAX_FILE_CHARS} 时截断并标注。
     *
     * @param ctx   工具上下文(提供工作目录、权限回调与文件状态缓存)
     * @param input 模型入参:{@code file_path}(必填)、{@code offset} / {@code limit}(可选)
     * @return 文件内容(或目录清单),末尾已统一截断
     * @throws ToolException 路径越界且被拒、目标不存在、文件不是 UTF-8 文本
     * @throws IOException   读文件/列目录失败
     */
    @Override
    public ToolResult invoke(ToolContext ctx, JsonNode input)
            throws ToolException, IOException {
        Path target = PathSafety.resolve(ctx.cwd(), input.path("file_path").asText(""));
        // 越界读取 → 动态询问(notes/13 D5 / FR-20 v0.2):非交互层(headless)askPermission 为拒绝
        if (!PathSafety.isInside(ctx.cwd(), target)) {
            if (ctx.askPermission() == null
                    || !ctx.askPermission().ask(NAME, input, "路径在工作目录之外: " + target)) {
                throw new ToolException("路径在工作目录之外,已拒绝: " + target
                        + "(可把该路径加入允许规则,或在确认后访问)");
            }
        }

        if (Files.isDirectory(target)) {
            return listDirectory(target);
        }
        if (!Files.isRegularFile(target)) {
            throw new ToolException("文件不存在或不可读: " + target);
        }

        boolean windowed = input.path("offset").isIntegralNumber() || input.path("limit").isIntegralNumber();
        long offset = input.path("offset").isIntegralNumber() ? Math.max(1, input.path("offset").asLong()) : 1;
        long limit = input.path("limit").isIntegralNumber() && input.path("limit").asLong() > 0
                ? input.path("limit").asLong()
                : Long.MAX_VALUE;

        // 超大文件走流式读(round 400):readAllLines 会先把整个文件载入堆,1M 上限拦不住 OOM。
        // 阈值按"字节"判断,与字符上限是两把尺子——这里只需判断"是否大到不该整体载入"。
        boolean streaming = Files.size(target) > STREAMING_THRESHOLD_BYTES;
        List<String> lines = streaming ? readLinesStreaming(target) : readTextLines(target);
        // 行数是否可信:只在"确实读到文件末尾"时为真。流式读因字符预算提前收手,
        // 意味着后面还有内容,此时不能宣称总行数(否则模型会以为文件就这么大)。
        boolean truncatedRead = streaming
                && lines.size() > 0
                && lines.get(lines.size() - 1) == STOP_SENTINEL;
        int lineCount = truncatedRead ? lines.size() - 1 : lines.size();

        StringBuilder content = new StringBuilder();
        content.append("### ").append(target.getFileName()).append(" (")
                .append(truncatedRead ? "至少 " + lineCount : String.valueOf(lineCount))
                .append(" 行)\n");
        if (windowed) {
            // 未给 limit 时 limit 为 Long.MAX_VALUE,`offset + limit - 1` 对 offset >= 2 会溢出成负数,
            // 导致静默返回空内容(模型误以为文件为空)。故先按剩余行数夹紧。
            long end = (limit >= Long.MAX_VALUE - offset) ? lineCount : Math.min(lineCount, offset + limit - 1);
            // 空文件时 end 会被夹到 0,而循环从 offset 开始本就不会执行;这里保证 end 不小于
            // offset-1,使 end 恒为"[已读到的最后一行]",后续 "剩余 N 行" 的判定才正确
            end = Math.max(end, offset - 1);
            if (offset > lineCount) {
                content.append(truncatedRead ? "(起始行超出本次已读范围)" : "(起始行超出文件行数)");
            }
            for (long i = offset; i <= end; i++) {
                content.append(String.format(Locale.ROOT, "%6d\t%s%n", i, lines.get((int) i - 1)));
            }
            if (end < lineCount) {
                content.append("…(剩余 ").append(lineCount - end).append(" 行未显示)");
            } else if (truncatedRead) {
                content.append("…(文件过大,仅读取到第 ").append(lineCount).append(" 行)")
                        .append("\n…(文件过大,已截断)");
            }
        } else {
            // 非行窗模式:输出原文。流式路径已在读取期按预算收手,这里的循环不会再触发截断;
            // 一次性读路径(小文件)沿用原有的"边拼边查"以防单文件仍超预算。
            // 哨兵行只作截断标记,不是文件内容,不能输出(round 400)。
            for (String line : lines) {
                if (line == STOP_SENTINEL) {
                    break;
                }
                content.append(line).append('\n');
                if (content.length() > MAX_FILE_CHARS) {
                    content.append("…(文件过大,已截断)");
                    break;
                }
            }
            if (truncatedRead) {
                content.append("…(文件过大,已截断)");
            }
        }
        if (content.length() > MAX_FILE_CHARS) {
            content.setLength((int) MAX_FILE_CHARS);
            content.append("\n…(文件过大,已截断)");
        }
        // read-before-write 支持:记录 路径→(mtime,size,内容指纹),供 Edit 校验(ADR-003;R497 加指纹)
        ctx.fileState().markRead(target, Files.getLastModifiedTime(target).toMillis(), Files.size(target),
                FileFingerprint.sha256OfFile(target));
        // 末尾仍走 TruncateService(round 400 明确定位为"防御性兜底",非常态路径):
        // Read 自己的预算是 MAX_FILE_CHARS(1M),而 TruncateService 默认 30k——
        // 两者不一致时,正文会被 30k 处横切,本工具写的"文件过大,已截断"标注会被切走,
        // 用户看到的是一句语义重复的 [内容过长,已截断]。故这里显式传入本工具的预算,
        // 让"谁的预算生效"只有一个答案;仅当内容仍超 1M 时才由兜底补刀。
        return ToolResult.of(TruncateService.truncate(content.toString(), MAX_FILE_CHARS).content());
    }

    /**
     * 按 UTF-8 读取全部行;非文本内容(二进制 / GBK 等)转成可读的 {@link ToolException},
     * 避免把 {@code Input length = 1} 这类底层信息抛给模型导致其无法自行纠正。
     *
     * @param target 已确认存在的普通文件
     * @return 按行切分的内容
     * @throws ToolException 文件不是合法 UTF-8 文本
     * @throws IOException   其它读失败
     */
    private static List<String> readTextLines(Path target) throws ToolException, IOException {
        try {
            return Files.readAllLines(target, StandardCharsets.UTF_8);
        } catch (CharacterCodingException e) {
            throw new ToolException("文件不是 UTF-8 文本(疑似二进制或 GBK 编码),无法按文本读取: "
                    + target.getFileName());
        }
    }

    /**
     * 逐行流式读取超大文件(round 400),**读够字符预算即停**。
     *
     * <p><b>为什么按字符预算而不是行数收手</b>:{@link #MAX_FILE_CHARS} 才是真正决定
     * "内容放不放得下"的约束,行数只是它的一个粗粒度代理。若按行数收手,调用方拿到
     * 一堆用不上的行,还得再判断一次"到底有多少行可用",行数头的可信性也随之含糊。
     * 按字符预算收手,"读到哪"与"输出到哪"就是同一个界限,行数头能给出准确答案。
     *
     * <p><b>末尾哨兵</b>:截断时在列表尾部追加 {@link #STOP_SENTINEL},让调用方区分
     * "读到文件末尾"与"因预算提前收手"——这两种情况下行数头的语义完全不同
     * (精确总数 vs "至少 N 行")。用一个只在内部流转的哨兵对象比传一个 boolean 更稳:
     * 它跟着数据走,不会因为调用方漏看某个返回值而失配。
     *
     * <p><b>非 UTF-8 的处理</b>:与一次性读路径一致,{@link CharacterCodingException}
     * 转成可读的 {@link ToolException}——但流式用 {@link BufferedReader},
     * 遇到非法字节默认替换为 U+FFFD 而不抛,故这里显式开启 REPORT 模式,
     * 让两条路径对"二进制文件"的判定<u>完全一致</u>,不因文件大小而改变行为。
     *
     * @param target 已确认存在的普通文件
     * @return 文件的若干行;因预算截断时末尾多一个 {@link #STOP_SENTINEL}
     * @throws ToolException 文件不是合法 UTF-8 文本
     * @throws IOException   读文件失败
     */
    private static List<String> readLinesStreaming(Path target) throws ToolException, IOException {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        List<String> lines = new ArrayList<>();
        // 与拼装期同口径计数:每行内容 + 1 个换行符。预算留一点余量给头部与标注,
        // 使拼装后的正文必然落在 MAX_FILE_CHARS 内,不需要二次裁切。
        long budget = MAX_FILE_CHARS - STREAMING_HEADROOM_CHARS;
        long used = 0;
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(Files.newInputStream(target), decoder))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (used + line.length() + 1 > budget) {
                    lines.add(STOP_SENTINEL); // 装不下了,后面还有内容 → 行数不可信
                    return lines;
                }
                lines.add(line);
                used += line.length() + 1;
            }
            return lines; // 读到 EOF:行数即精确总数
        } catch (MalformedInputException | UnmappableCharacterException e) {
            throw new ToolException("文件不是 UTF-8 文本(疑似二进制或 GBK 编码),无法按文本读取: "
                    + target.getFileName());
        }
    }

    /**
     * 列出目录下条目(只一层,不递归),按文件名排序,dir/file 前缀区分类型。
     *
     * @param dir 目标目录
     * @return 形如 {@code ### 目录名/} + {@code dir  xxx} / {@code file xxx} 的清单
     * @throws IOException 列目录失败
     */
    private static ToolResult listDirectory(Path dir) throws IOException {
        List<Path> entries;
        try (Stream<Path> stream = Files.list(dir)) {
            entries = stream.sorted(Comparator.comparing(p -> p.getFileName().toString())).toList();
        }
        // 根目录 getFileName() 返回 null,直接 toString 会 NPE
        String dirName = dir.getFileName() == null ? dir.toString() : dir.getFileName().toString();
        StringBuilder content = new StringBuilder("### ").append(dirName).append("/\n");
        int shown = 0;
        for (Path entry : entries) {
            if (shown >= MAX_DIR_ENTRIES) {
                content.append("…(条目过多,仅显示前 ").append(MAX_DIR_ENTRIES).append(" 个)");
                break;
            }
            content.append(Files.isDirectory(entry) ? "dir  " : "file ")
                    .append(entry.getFileName()).append('\n');
            shown++;
        }
        return ToolResult.of(content.toString());
    }
}
