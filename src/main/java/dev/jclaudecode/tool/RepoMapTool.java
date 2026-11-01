package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * RepoMap 工具(FR-15 / notes/06 §1 aider 学习):
 * 生成仓库结构图——用正则提取 Java 类/接口/方法签名,按文件组织输出,
 * 让模型"知道去哪找"而非盲目读文件。
 *
 * 实现说明:
 * - v0.2 用正则近似提取(零依赖);v0.3+ 换 tree-sitter-java 精确提取 def/ref
 * - 输出只含签名+行号,省略方法体,token 预算可控
 * - 有 chat_files 时 repo-map 占 1/8;无文件时可占 8 倍(参照 aider map_mul_no_files)
 *
 * 已知偏差(不要照 schema 字面理解):
 * - 排序用的是**最后修改时间**而非 aider 的 PageRank:后者要全仓词频统计,当前版本不引入;
 *   效果上"最近改过的文件最可能是当前任务相关"已够用。
 * - 符号提取是逐行正则近似(见 {@link #DEF_PATTERN} 的说明),不是 tree-sitter 精确提取 ——
 *   跨行声明(参数折行、注解堆叠)会被漏掉。
 * - 只扫描 {@code .java},且跳过 {@code .git} / {@code target} / {@code node_modules};
 *   非 Java 仓库会直接返回"(未找到 Java 文件)"。
 */
public final class RepoMapTool implements Tool {

    public static final String NAME = "RepoMap";

    /**
     * 正则提取:类/接口/枚举/record 定义 + 方法签名。
     *
     * <p>注:{@link #extractSymbols} 当前用的是逐行 {@code String#matches} 判定,并未使用本
     * Pattern;保留它是从"单次正则扫描"演进到逐行判定过程中的遗留,待 v0.3 上 tree-sitter
     * 精确提取时一并清理(本轮为保证零逻辑改动,不删除)。
     */
    private static final Pattern DEF_PATTERN = Pattern.compile(
            "^\\s*(?:public|private|protected|static|final|abstract|sealed|non-sealed|\\s)*" +
            "(?:class|interface|enum|record)\\s+(\\S+)" +
            "|^\\s*(?:public|private|protected|static|final|abstract|synchronized|native|\\s)*" +
            "(?:<[^>]+>\\s+)?\\S+\\s+(\\w+)\\s*\\([^)]*\\)",
            Pattern.MULTILINE
    );

    /** 符号总数上限:即使文件再多,地图也不超过这个体量(截断会明确标注)。 */
    private static final int MAX_SYMBOLS = 200;
    /** 单条签名超过这个字符数就截断 —— 超长泛型/参数列表会淹没其它信息。 */
    private static final int MAX_SIGNATURE_CHARS = 120;
    /** R542(P2-9)：单文件解析上限，与 GrepTool 的 4MB 口径一致（超限跳文件而不是整读）。 */
    private static final long MAX_PARSE_BYTES = 4L * 1024 * 1024;

    /**
     * {@code max_tokens} 的缺省预算(FR-15 的"token 预算"):与 schema 描述保持一致。
     *
     * <p><b>为什么默认给 1024 而不是"不限制"</b>:schema 是模型唯一能看到的契约,模型会按
     * 1024 预期输出;实现比契约宽松会让模型对"何时被截断"判断失准。代价是大型仓库在默认
     * 预算下会被截断(200 符号上限约合 2500 token,故默认预算约留 80 符号),但截断处必然
     * 标注并提示"可传更大的 max_tokens",模型据此可主动调大 —— 这正是把上限交给模型
     * 而不是硬编死的意义。
     */
    static final int DEFAULT_MAX_TOKENS = 1024;

    /**
     * {@code max_tokens} 可传上限:与 {@link #MAX_SYMBOLS} 同为"防模型把整仓塞进上下文"的护栏。
     * 取 8192(约 320 符号)已超过 {@link #MAX_SYMBOLS} 的 200,即传满上限时真正先生效的仍是
     * 符号数上限 —— 两道护栏职责不重叠,不会出现"调大 max_tokens 却因符号上限卡住"的困惑。
     */
    static final int MAX_TOKENS_LIMIT = 8192;

    /**
     * @return 本工具的契约:{@code path} 与 {@code max_tokens} 均可选;readOnly=true、
     *         destructive=false。{@code max_tokens} 的缺省/上限/非法值口径见
     *         {@link #resolveMaxTokens}
     */
    @Override
    public ToolSpec spec() {
        ObjectNode properties = JsonNodeFactory.instance.objectNode();
        properties.putObject("path").put("type", "string")
                .put("description", "起始目录(相对工作目录,默认 \".\")");
        properties.putObject("max_tokens").put("type", "integer")
                .put("description", "输出 token 预算(默认 " + DEFAULT_MAX_TOKENS
                        + ",上限 " + MAX_TOKENS_LIMIT + ");超出则截断并标注。"
                        + "仓库大、想看全貌就调大它;非整数或 <= 0 按默认处理");

        ObjectNode parameters = JsonNodeFactory.instance.objectNode();
        parameters.put("type", "object");
        parameters.set("properties", properties);
        parameters.putArray("required");
        return new ToolSpec(NAME,
                "生成仓库结构图:列出文件中的类/方法签名与行号,省略函数体。" +
                "帮你知道去哪找代码,比盲目读文件高效。" +
                "有需要再用 Read/Grep 深入查看特定文件。",
                parameters, true, false);
    }

    /**
     * 解析模型传入的 {@code max_tokens},收敛为一个确定生效的预算。
     *
     * <p><b>边界口径</b>(与 {@code BashTool} 的 timeout 处理同源 —— 模型入参是不可信输入,
     * 不能让它把工具变成不可用状态):
     * <ul>
     *   <li>缺省 / 非整数(JSON 里写成字符串等) / {@code <= 0} → {@link #DEFAULT_MAX_TOKENS};</li>
     *   <li>超上限 → 夹到 {@link #MAX_TOKENS_LIMIT};</li>
     *   <li>正常值 → 原样采用。</li>
     * </ul>
     *
     * <p>为什么 {@code <= 0} 走默认而不是"如实输出空":{@code max_tokens=0} 若被照做,模型会拿到
     * 空字符串 —— 既看不到仓库长什么样,也看不出"被截断了",那比多给一点内容更糟。
     *
     * @param input 模型入参(可能不含该字段)
     * @return 生效的 token 预算(&gt;= {@link #DEFAULT_MAX_TOKENS})
     */
    static int resolveMaxTokens(JsonNode input) {
        if (input == null || !input.path("max_tokens").isIntegralNumber()) {
            return DEFAULT_MAX_TOKENS;
        }
        long requested = input.path("max_tokens").asLong();
        if (requested <= 0) {
            return DEFAULT_MAX_TOKENS;
        }
        return (int) Math.min(requested, MAX_TOKENS_LIMIT);
    }

    /**
     * 生成仓库结构图:按文件组织输出类/方法签名与行号。
     *
     * <p>前置条件:起始目录存在且位于 cwd 内。
     *
     * <p><b>边界行为</b>:
     * <ul>
     *   <li>找不到 Java 文件 → 返回"(未找到 Java 文件)";</li>
     *   <li>token 预算({@code max_tokens},缺省 {@link #DEFAULT_MAX_TOKENS})用尽 →
     *       停止并标注"max_tokens 预算已用尽";</li>
     *   <li>符号总数达到 {@link #MAX_SYMBOLS} → 停止并标注"符号数超限";</li>
     *   <li>输出末尾再经 {@link TruncateService} 兜底截断(字符级最后一道防线)。</li>
     * </ul>
     *
     * <p><b>截断粒度是"整文件"</b>:宁可少给几个文件,也不给模型半张结构图 ——
     * 半张文件的方法列表比没有更容易误导(模型会以为那就是该文件的全部)。
     * 同理<b>第一个文件块无条件保留</b>:本工具的核心用途是"知道去哪找",
     * 空输出等于没干活,也比超预算更糟。
     *
     * @param ctx   工具上下文,提供工作目录
     * @param input 模型入参:{@code path}(可选,默认 ".")、{@code max_tokens}(可选,口径见 {@link #resolveMaxTokens})
     * @return 形如 {@code 相对路径:} + {@code L行号: 签名} 的结构图文本
     * @throws ToolException 目录不存在或路径越界
     * @throws IOException   目录遍历失败
     */
    @Override
    public ToolResult invoke(ToolContext ctx, JsonNode input) throws ToolException, IOException {
        String rootText = input.path("path").asText(".");
        Path root = PathSafety.resolveInside(ctx.cwd(), rootText);
        if (!Files.isDirectory(root)) {
            throw new ToolException("目录不存在: " + root);
        }

        // 收集所有 Java 文件
        List<Path> javaFiles = new ArrayList<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                // R521(notes/430,round 490 同族):不开 FOLLOW_LINKS 时 visitFile 也会收到
                // 符号链接文件(属性是链接自身的),endsWith(".java") 命中后 extractSymbols
                // 读内容时却会<b>穿过</b>链接 —— cwd 内一个指向区外源文件的软链等于把
                // 区外内容免确认喂给模型。链接文件一律跳过。
                if (attrs.isSymbolicLink()) {
                    return FileVisitResult.CONTINUE;
                }
                if (file.toString().endsWith(".java")) {
                    javaFiles.add(file);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                String name = dir.getFileName() != null ? dir.getFileName().toString() : "";
                if (name.equals(".git") || name.equals("target") || name.equals("node_modules")) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                // R521(notes/430):Windows junction 在 NOFOLLOW 语义下仍是目录、
                // walkFileTree 会照常下钻,而它指向的往往是 cwd 之外 —— 真实路径锚定
                // 一次,越界目录整树跳过(walkFileTree 可真剪枝,不像 stream walk 只能
                // 过滤)。POSIX 的目录符号链接本就不被跟随,此检查对它无额外影响。
                if (!PathSafety.isInside(ctx.cwd(), dir)) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            // R518 同口径(审查 R23):不可读文件/坏符号链接默认会从 walkFileTree 抛出
            // 炸掉整个回合;跳过即可 —— 仓库结构图是尽力而为的概览,少一个文件无损。
            @Override
            public FileVisitResult visitFileFailed(Path file, java.io.IOException exc) {
                return FileVisitResult.CONTINUE;
            }
        });

        if (javaFiles.isEmpty()) {
            return ToolResult.of("(未找到 Java 文件)");
        }

        // 按修改时间降序排序(参照 aider:最近改过的文件最可能是当前任务相关,
        // 而截断只保留前面的 —— 排序策略直接决定截断时留下什么)
        javaFiles.sort(Comparator.comparing((Path p) -> {
            try { return Files.getLastModifiedTime(p).toMillis(); }
            catch (IOException e) { return 0L; }
        }).reversed());

        // 为每个文件提取符号
        Map<String, List<String>> fileSymbols = new LinkedHashMap<>();
        for (Path file : javaFiles) {
            String rel = root.relativize(file).toString().replace('\\', '/');
            List<String> symbols = extractSymbols(file);
            if (!symbols.isEmpty()) {
                fileSymbols.put(rel, symbols);
            }
        }

        // 构建输出:token 预算与符号数上限两道护栏,任一先到即停(见本方法 Javadoc)
        int budgetTokens = resolveMaxTokens(input);
        StringBuilder out = new StringBuilder();
        int symbolCount = 0;
        int usedTokens = 0;
        boolean budgetExhausted = false;
        for (var entry : fileSymbols.entrySet()) {
            if (symbolCount >= MAX_SYMBOLS) {
                out.append("\n…(符号数超限 ").append(MAX_SYMBOLS).append(",已截断)");
                break;
            }
            FileBlock block = renderFileBlock(entry.getKey(), entry.getValue(), MAX_SYMBOLS - symbolCount);
            int blockTokens = dev.jclaudecode.loop.TokenEstimator.estimateText(block.text());
            // 第一个文件块无条件保留(symbolCount == 0),此后按整文件粒度截断
            if (symbolCount > 0 && usedTokens + blockTokens > budgetTokens) {
                budgetExhausted = true;
                break;
            }
            out.append(block.text());
            usedTokens += blockTokens;
            symbolCount += block.symbols();
        }
        if (budgetExhausted) {
            out.append("\n…(max_tokens 预算 ").append(budgetTokens)
                    .append(" 已用尽,已截断;需要更完整的结构图请传更大的 max_tokens,上限 ")
                    .append(MAX_TOKENS_LIMIT).append(")\n");
        }

        TruncateService.Result result = TruncateService.truncate(out.toString(), 0);
        return ToolResult.of(result.content());
    }

    /**
     * 单个文件的渲染结果:{@code text} 是可直接拼进输出的块,{@code symbols} 是实际写出的
     * 符号数。
     *
     * <p>为什么连符号数一起返回:预算扣减必须知道"这一块真的写了几个符号",而从渲染后的
     * 文本里数行反推是脆弱的(签名本身可能含换行以外的形态,文件头也不是符号)——
     * 反推出来的数一旦偏大,就会提前触发截断,让模型莫名丢掉后面的文件。
     */
    private record FileBlock(String text, int symbols) {
    }

    /**
     * 渲染单个文件的结构图块:{@code 相对路径:} + 缩进签名行 + 尾随空行。
     *
     * <p>整块一次成型、不切半:{@code symbolLimit} 之外的签名直接不写(调用方随后会追加
     * "符号数超限"标注),这样截断只可能发生在文件边界。
     *
     * @param relPath     相对工作目录的路径(已用 {@code /} 规范化)
     * @param symbols     该文件的符号列表
     * @param symbolLimit 本块最多可写出的符号数(= 剩余预算)
     * @return 渲染结果(含实际写出的符号数)
     */
    private static FileBlock renderFileBlock(String relPath, List<String> symbols, int symbolLimit) {
        StringBuilder sb = new StringBuilder(relPath).append(":\n");
        int used = 0;
        for (String symbol : symbols) {
            if (used >= symbolLimit) {
                break;
            }
            sb.append("  ").append(symbol).append('\n');
            used++;
        }
        sb.append('\n');
        return new FileBlock(sb.toString(), used);
    }

    /**
     * 用逐行正则从 Java 文件里提取类定义与方法签名(带行号)。
     *
     * <p>为什么逐行而不是整文匹配:跨行的声明(参数折行、注解堆叠)会让整文正则
     * 指数级回溯;逐行扫描是 O(行数) 的近似,代价是跨行签名会被漏掉 —— 对"去哪找代码"
     * 这个用途,漏掉几条签名远好过卡死。
     *
     * <p>读失败(权限/编码)返回空列表而非抛错:一个文件打不开不该让整张地图失败。
     *
     * @param file 目标 Java 文件
     * @return 形如 {@code L12: public void foo()} 的签名列表;读失败或无符号时为空列表
     */
    private static List<String> extractSymbols(Path file) {
        try {
            // R542(P2-9)：整读前先卡体积。台账里“RepoMapTool 整读大文件”挂账多轮未落地：
            // 本方法对每个 .java 无条件 readString + split("\\n")，而下方的方法签名正则对
            // “单行几十万字节的生成/混淆 Java 文件”是 O(L²) 回溯；抛 OutOfMemoryError 时
            // AgentLoop.invokeTool 只接 Interrupted/ToolException/IOException/RuntimeException，
            // **Error 会直接穿透**并炸掉整轮（留下孤儿 tool_use）—— 正是 notes/336 立起来的
            // “会话不得因工具而永久卡死”防线被从下面绕过。口径与 GrepTool 一致（4MB）。
            if (Files.size(file) > MAX_PARSE_BYTES) {
                return List.of();
            }
            String content = Files.readString(file, StandardCharsets.UTF_8);
            String[] lines = content.split("\\n");
            List<String> symbols = new ArrayList<>();

            for (int i = 0; i < lines.length; i++) {
                String line = lines[i].strip();
                // 类/接口/枚举/record 定义
                if (line.matches(".*(?:class|interface|enum|record)\\s+\\S+.*")) {
                    // 提取类名部分(去掉修饰符)
                    String sig = line.replaceAll("^(public|private|protected|static|final|abstract|sealed|non-sealed|\\s)*", "").strip();
                    // 截断 extends/implements 后面的部分(如果有)
                    sig = sig.replaceAll("\\s+(extends|implements)\\s+.*", "").strip();
                    if (sig.length() > MAX_SIGNATURE_CHARS) {
                        sig = TruncateService.safeCut(sig, MAX_SIGNATURE_CHARS) + "…";
                    }
                    symbols.add("L" + (i + 1) + ": " + sig);
                }
                // 方法签名(简化:包含括号且不是空行)
                else if (line.matches(".*\\w+\\s*\\([^)]*\\).*") && !line.startsWith("//") && !line.startsWith("*")) {
                    // 只取方法签名行(去掉方法体开头的 { )
                    if (line.contains("{") || (i + 1 < lines.length && lines[i + 1].strip().startsWith("{"))) {
                        String sig = line.replaceAll("\\{.*$", "").strip();
                        if (sig.length() > MAX_SIGNATURE_CHARS) sig = TruncateService.safeCut(sig, MAX_SIGNATURE_CHARS) + "…";
                        if (!sig.isEmpty() && !sig.startsWith("//") && !sig.startsWith("/*")) {
                            symbols.add("L" + (i + 1) + ": " + sig);
                        }
                    }
                }
            }
            return symbols;
        } catch (IOException e) {
            return List.of();
        }
    }
}
