package dev.jclaudecode.cli;

import dev.jclaudecode.model.ContentBlock;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * @文件引用展开(notes/373,阶段十 G61;notes/385 起支持图片附件):
 * 输入里的 {@code @路径} 若指向存在的文件,展开为带头的引用块注入消息——
 * 省掉"先说看哪个文件、再等模型调 Read"的一个来回。
 *
 * <p><b>图片走另一条路</b>:扩展名在白名单里的路径({@code @shot.png}),
 * 或用显式形式 {@code @img:任意路径}(无扩展名/非常见扩展名时用)时,
 * <b>不注入文本而是附加为 image 块</b>——把 1MB 截图 base64 灌进文本毫无意义,
 * 模型要的是能"看"的图。
 *
 * <p><b>防误伤</b>:只展开"确实存在的文件";@字样出现在邮箱、社交回复里时
 * 目标不是文件,原样保留。路径含空格不支持(与三家参照一致)。
 *
 * <p><b>限额</b>:文本单文件 {@link #MAX_FILE_CHARS} 字符;
 * 图片按 {@link #IMAGE_TYPES} 白名单 + {@link #MAX_IMAGE_BYTES} 单张上限
 * + {@link #MAX_IMAGES} 张数上限。任何一项被拒都<b>不改写原 token</b> 并给出可读原因
 * ——静默丢弃附件比报错更糟,用户会以为模型"看不见图"却不知道原因。
 */
public final class AtMention {

    /** @token 的匹配形态:非空白连续串(路径不含空格,见类注释)。 */
    private static final Pattern TOKEN = Pattern.compile("@(\\S+)");
    /** 单文件展开的字符上限。 */
    public static final int MAX_FILE_CHARS = 2000;
    /** 显式图片前缀:{@code @img:<路径>}。 */
    public static final String IMAGE_PREFIX = "img:";
    /** 支持的图片类型(与 Anthropic / OpenAI 都有共识的常见格式)。 */
    public static final Set<String> IMAGE_TYPES = Set.of("png", "jpg", "jpeg", "gif", "webp");
    /** 单张图片字节上限(5MB);超限拒绝并说明。 */
    public static final int MAX_IMAGE_BYTES = 5 * 1024 * 1024;
    /** 单条消息图片张数上限。 */
    public static final int MAX_IMAGES = 4;

    private AtMention() {
    }

    /**
     * 展开结果。
     *
     * @param text     展开后的文本(命中的文本引用被替换为引用块;图片被替换为一行说明)
     * @param images   待附加的图片块(可能为空)
     * @param warnings 被拒绝的附件原因(给用户看;空=全部处理成功)
     */
    public record Expanded(String text, List<ContentBlock.Image> images, List<String> warnings) {
    }

    /**
     * 展开输入中的 @文件引用(纯文本口径,不附加图片)。
     *
     * <p>图片类 token 在这里<b>保持原样</b>:该入口无法附加图片,
     * 若替换成"[图片已附加]"会造成"说了附加但没附"的谎报。
     * 要图片请走 {@link #expandWithImages}。
     *
     * @param cwd   相对路径的基准目录
     * @param input 用户原始输入
     * @return 展开后的文本;没有任何引用命中时原样返回(逐字不变)
     */
    public static String expand(Path cwd, String input) {
        return expandInternal(cwd, input, false).text();
    }

    /**
     * 展开 @文件引用与 @图片附件(notes/385)。
     *
     * @param cwd   相对路径的基准目录
     * @param input 用户原始输入
     * @return 文本 + 图片块 + 被拒原因;无命中时文本逐字不变
     */
    public static Expanded expandWithImages(Path cwd, String input) {
        return expandInternal(cwd, input, true);
    }

    private static Expanded expandInternal(Path cwd, String input, boolean attachImages) {
        List<ContentBlock.Image> images = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        if (input == null || !input.contains("@")) {
            return new Expanded(input, images, warnings);
        }
        Matcher matcher = TOKEN.matcher(input);
        StringBuilder sb = new StringBuilder();
        int last = 0;
        boolean changed = false;
        while (matcher.find()) {
            String raw = matcher.group(1);
            String pathPart = stripImagePrefix(raw);
            Path file = resolveSafely(cwd, pathPart);
            if (file == null || !Files.isRegularFile(file)) {
                continue; // 不是文件,保留原样
            }
            if (raw.startsWith(IMAGE_PREFIX) || isImageMention(pathPart)) {
                if (!attachImages) {
                    continue; // 纯文本入口:不谎报附件
                }
                sb.append(input, last, matcher.start());
                sb.append(attachImage(raw, pathPart, file, images, warnings));
                last = matcher.end();
                changed = true;
                continue;
            }
            sb.append(input, last, matcher.start());
            sb.append(quoteBlock(raw, file));
            last = matcher.end();
            changed = true;
        }
        if (!changed) {
            return new Expanded(input, images, warnings);
        }
        sb.append(input.substring(last));
        return new Expanded(sb.toString(), images, warnings);
    }

    /** {@code img:} 前缀表示"显式要求按图片附加";否则原样返回。 */
    private static String stripImagePrefix(String raw) {
        return raw.startsWith(IMAGE_PREFIX) ? raw.substring(IMAGE_PREFIX.length()) : raw;
    }

    /** 是否按图片处理:显式前缀,或扩展名命中白名单。 */
    static boolean isImageMention(String path) {
        int dot = path.lastIndexOf('.');
        if (dot < 0) {
            return false;
        }
        return IMAGE_TYPES.contains(path.substring(dot + 1).toLowerCase(Locale.ROOT));
    }

    /** 扩展名 → MIME;非白名单返回 null。 */
    static String mediaTypeOf(String path) {
        int dot = path.lastIndexOf('.');
        if (dot < 0) {
            return null;
        }
        return switch (path.substring(dot + 1).toLowerCase(Locale.ROOT)) {
            case "png" -> "image/png";
            case "jpg", "jpeg" -> "image/jpeg";
            case "gif" -> "image/gif";
            case "webp" -> "image/webp";
            default -> null;
        };
    }

    /**
     * 读文件并附加为图片块;任一道闸不过则<b>原样返回 token</b> 并把原因记进 warnings。
     */
    private static String attachImage(String raw, String pathPart, Path file,
            List<ContentBlock.Image> images, List<String> warnings) {
        String mediaType = mediaTypeOf(pathPart);
        if (mediaType == null) {
            warnings.add("不支持的图片格式,未附加: " + pathPart
                    + "(支持 " + String.join("/", IMAGE_TYPES) + ")");
            return "@" + raw;
        }
        if (images.size() >= MAX_IMAGES) {
            warnings.add("单条消息最多 " + MAX_IMAGES + " 张图片,未附加: " + pathPart);
            return "@" + raw;
        }
        try {
            long size = Files.size(file);
            if (size > MAX_IMAGE_BYTES) {
                warnings.add("图片超过 " + (MAX_IMAGE_BYTES / 1024 / 1024) + "MB 上限,未附加: "
                        + pathPart + "(实际 " + (size / 1024) + "KB)");
                return "@" + raw;
            }
            String base64 = Base64.getEncoder().encodeToString(Files.readAllBytes(file));
            images.add(new ContentBlock.Image(mediaType, base64, pathPart));
            return "[图片已附加: " + pathPart + " (" + size / 1024 + "KB, " + mediaType + ")]";
        } catch (Exception e) {
            warnings.add("读取图片失败,未附加: " + pathPart + "(" + e.getMessage() + ")");
            return "@" + raw;
        }
    }

    /** 解析相对/绝对路径;解析失败或越界按"不存在"处理(展开是尽力而为)。 */
    private static Path resolveSafely(Path cwd, String raw) {
        try {
            // R544(P1-4)：只 normalize 不判包含，等于把 cwd 边界整个绕过：
            // 项目 .jclaudecode/commands/foo.md 里写 `@../../.ssh/id_rsa`，用户敲 /foo
            // 就会在**无权限提示、无信任门（ProjectTrust 只管 hooks/MCP）、无告警**的情况下
            // 把目录外文件灌进请求体（Skills 展开文本会二次进入 @ 解析，Cli:1439→1450）。
            // A 批刚把“路径多写法归一化”当安全面处理，本行就是绕过那道门的旁路。
            //
            // R547：改用 PathSafety.isInside。R544 那版用 `p.startsWith(root)` 判边界，
            // 是**词法**比较 —— cwd 内一个 junction（`mklink /J`，不需要管理员）指向区外
            // 时它返回 true，而 toRealPath 显示文件其实在区外：
            //     raw=link/id_rsa -> startsWith(root)=true, toRealPath='<outside>\id_rsa'
            // 后果与 R544 描述的完全一致（区外私钥无提示进请求体），只是绕的形态从 `../`
            // 换成了链接。R521 已经踩过同一个坑（notes/430），当时只修了 walk 那一条路径，
            // 没把 isInside 推广到所有边界判定点 —— 这里补上。
            Path p = cwd.toAbsolutePath().normalize().resolve(raw).normalize();
            if (!dev.jclaudecode.tool.PathSafety.isInside(cwd, p)) {
                System.err.println("[警告] @引用越出工作区，已按不存在处理: " + raw
                        + "（引用只在项目目录内展开；确实需要外部文件请用 Read 工具，它会问你）");
                return null;
            }
            return p;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String quoteBlock(String mention, Path file) {
        String content;
        boolean truncated;
        try {
            // 第 21 批:只读前 MAX_FILE_CHARS+1 个字符,不再为 2000 字符预览整读大文件
            // (整读会在超大文件上直接吃满堆;前缀后的坏字节也不再阻断预览)。
            dev.jclaudecode.tool.TextFilePrefix.Result prefix =
                    dev.jclaudecode.tool.TextFilePrefix.read(file, MAX_FILE_CHARS);
            content = prefix.text();
            truncated = prefix.truncated();
        } catch (Exception e) {
            // 读不出(二进制/权限)就不展开——原样保留 @token,模型可自行 Read 得到可读错误
            return "@" + mention;
        }
        String head = "\n--- 引用文件 @" + mention + " ---\n";
        if (!truncated) {
            return head + content.stripTrailing() + "\n--- 引用结束 ---\n";
        }
        return head + dev.jclaudecode.tool.TruncateService.safeCut(content, MAX_FILE_CHARS).stripTrailing()
                + "\n…(超长已截断,全文请用 Read 工具读取: " + mention + ")\n--- 引用结束 ---\n";
    }
}
