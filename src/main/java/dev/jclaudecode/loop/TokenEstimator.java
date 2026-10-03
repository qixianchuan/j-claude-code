package dev.jclaudecode.loop;

import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;

import java.util.List;
import java.util.Locale;

/**
 * Token 估算工具(notes/09/10 学习;round 32/notes/34 修订):粗估消息列表的 token 数,
 * 用于压缩触发判断与上下文占用显示。
 *
 * <p><b>这是估算,不是精确计数</b>:实现上没有接真正的 tokenizer(那需要引入模型侧的词表),
 * 而是把消息序列化成 JSON 后按<b>码点分类</b>折算(notes/34 D1)。旧实现统一按
 * {@code 字符数 / 4.0} 折算,对中文严重失真(1 个 CJK 字符通常要 1~2 个 token,只算
 * 0.25~0.5 个,低估 3~6 倍),导致中文会话压缩触发偏晚、可能溢出上下文。
 *
 * <p><b>分类规则</b>(notes/34 D1,Claude tokenizer 行为:汉/韩/emoji 无词界、逐字符 token 化):
 * <ul>
 *   <li>ASCII(0x00~0x7F):约 4 字符 ≈ 1 token(英文经验法则);</li>
 *   <li>CJK 表意区(0x4E00~0x9FFF 等):约 1.2 字符 ≈ 1 token(逐字符,常见字 1 字 ≈ 1 token);</li>
 *   <li>其余(emoji/符号/其它非 ASCII):约 2 字符 ≈ 1 token(介于两者之间)。</li>
 * </ul>
 */
public final class TokenEstimator {

    /**
     * 各类码点的折算:每 token 对应的字符数(notes/34 D1)。
     * 数值越小表示该字符类越"费 token"。
     */
    private static final double ASCII_CHARS_PER_TOKEN = 4.0;
    private static final double CJK_CHARS_PER_TOKEN = 1.2;
    private static final double OTHER_CHARS_PER_TOKEN = 2.0;

    private TokenEstimator() {
    }

    /**
     * 估算消息列表的 token 数:把每条消息序列化成 JSON,按码点分类累计折算。
     *
     * <p>用序列化后的 JSON 而不是纯文本,是为了把 role、tool_use 的 id/name 与参数名等结构性开销
     * 也算进去 —— 这些在真实请求里同样占 token。JSON 的引号/花括号属 ASCII 按 4 字符/token,
     * 中文内容按 ~1.2 字符/token(round 32 修复,误差压到 ±30% 内,NFR-10)。
     *
     * @param messages 待估算的消息列表
     * @return 估算 token 数(向上取整)
     */
    /**
     * 单张图片的折算成本(notes/385)。
     *
     * <p><b>为什么不能用 base64 字符数折算</b>:一张 1MB 的截图 base64 后约 140 万字符,
     * 按本类的字符折算规则会算出"几十万 token"——足以让上下文预算当场爆掉、
     * 触发毫无必要的压缩。真实成本取决于像素(Anthropic 的经验式是 宽×高/750,
     * 常见截图约 1000~1600),故这里取一个固定值,宁可粗也不能让估算失真到改变行为。
     */
    static final int IMAGE_TOKEN_COST = 1500;

    public static int estimate(List<Message> messages) {
        double tokens = 0;
        for (Message m : messages) {
            tokens += tokensOfMessage(m);
        }
        return (int) Math.ceil(tokens);
    }

    /**
     * 单条消息的折算:图片块不计 base64 长度,按 {@link #IMAGE_TOKEN_COST} 固定成本;
     * 其余块照旧按 JSON 字符折算(结构性开销也要算进去)。
     */
    private static double tokensOfMessage(Message m) {
        int images = 0;
        StringBuilder rest = new StringBuilder();
        for (ContentBlock block : m.content()) {
            if (block instanceof ContentBlock.Image) {
                images++;
            } else {
                rest.append(block.toJsonNode().toString());
            }
        }
        return tokensOf(rest.toString()) + (double) images * IMAGE_TOKEN_COST;
    }

    /**
     * 单条消息的 token 估算,折算方式与 {@link #estimate} 一致(用于压缩时逐条累加预算)。
     *
     * @param message 待估算的消息
     * @return 估算 token 数(向上取整)
     */
    public static int estimateMessage(Message message) {
        return (int) Math.ceil(tokensOfMessage(message));
    }

    /**
     * 估算任意一段文本的 token 数(工具侧按 token 预算截断输出时用)。
     *
     * <p><b>为什么需要这个入口</b>:生成输出时按预算截断是本仓多处工具的共同需求
     * (如 {@code RepoMapTool} 的 {@code max_tokens}),而 {@link #estimate(List)} 只吃消息列表。
     * 折算规则(ASCII 4.0 / CJK 1.2 / 其余 2.0,notes/34 D1)只有 {@link #tokensOf} 这一份实现;
     * 工具侧若自行按字符数折算就成了第二份规则 —— 一旦两处漂移,同一个"预算"在不同工具里
     * 含义就会不同,模型看到的截断行为也无从预期。故在此开唯一出口。
     *
     * @param text 待估算文本;{@code null} 或空串视为 0 token
     * @return 估算 token 数(向上取整)
     */
    public static int estimateText(String text) {
        return (text == null || text.isEmpty()) ? 0 : (int) Math.ceil(tokensOf(text));
    }

    /** 按码点分类折算一段文本为 token 数(notes/34 D1)。 */
    private static double tokensOf(String text) {
        double tokens = 0;
        int i = 0;
        while (i < text.length()) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (cp < 0x80) {
                tokens += 1.0 / ASCII_CHARS_PER_TOKEN;
            } else if (isCjk(cp)) {
                tokens += 1.0 / CJK_CHARS_PER_TOKEN;
            } else {
                tokens += 1.0 / OTHER_CHARS_PER_TOKEN;
            }
        }
        return tokens;
    }

    /** CJK 表意区(notes/34:汉/韩/日表意字符逐字符 token 化,按 ~1.2 字符/token)。 */
    private static boolean isCjk(int cp) {
        return (cp >= 0x4E00 && cp <= 0x9FFF)          // CJK 统一表意文字(基本区)
                || (cp >= 0x3400 && cp <= 0x4DBF)      // 扩展 A
                || (cp >= 0x20000 && cp <= 0x2A6DF)    // 扩展 B
                || (cp >= 0xAC00 && cp <= 0xD7AF)      // 韩文音节
                || (cp >= 0x3040 && cp <= 0x30FF);     // 日文假名(平/片)
    }

    /**
     * Token 使用占比。
     *
     * <p><b>已知缺陷</b>:结果被 {@code Math.min(1.0, ...)} 夹在 1.0 以内,所以超限时也只会返回 1.0,
     * 下游 {@link #status} 的 {@code ratio > 1.0} 分支永远不成立,即 {@link TokenStatus#OVER_LIMIT}
     * <b>当前不可达</b>。夹取本意是让显示层的百分比不超过 100%,但副作用是丢掉了"已超限"这个信号;
     * 若要真正区分超限,需要去掉夹取或改用未夹取的估算值判断,同时改 {@link #status} 的判定顺序。
     *
     * @param messages     待估算的消息列表
     * @param contextLimit 上下文窗口总容量;{@code <= 0} 时视为未知,返回 0
     * @return 占用比例;可超过 1.0(超限信号,notes/34 D2 去夹断,供 {@link #status} 判 OVER_LIMIT)
     */
    public static double usageRatio(List<Message> messages, int contextLimit) {
        if (contextLimit <= 0) return 0;
        // round 32/notes/34 D2:不再 Math.min 夹断 —— 夹断会吞掉"已超限"信号,
        // 使 status 的 ratio>1.0 分支永不成立(OVER_LIMIT 不可达)。真实比例直接返回,
        // 显示层需要夹 100 的地方自行处理(statusText)。
        return (double) estimate(messages) / contextLimit;
    }

    /** token 警告状态(notes/05b PDF ch19.1:60%/80%/100%)。 */
    public enum TokenStatus {
        OK,         // <60%
        WARNING,    // 60-80%
        CRITICAL,   // 80-100%
        OVER_LIMIT  // >100%(round 32/notes/34 D2:usageRatio 去夹断后可达)
    }

    /**
     * 判定 token 警告等级(notes/05b PDF ch19.1 的 60%/80%/100% 三档)。
     *
     * <p>round 32/notes/34 D2 修订:{@link #usageRatio} 不再夹断,超限时返回真实比例 >1.0,
     * 因此本方法先判 {@link TokenStatus#OVER_LIMIT}(>100%)再判 80%/60% 档 —— 判定顺序不可倒,
     * 否则超限会被误判成 CRITICAL。
     *
     * @param messages     待估算的消息列表
     * @param contextLimit 上下文窗口总容量
     * @return {@link TokenStatus#OK} / {@link TokenStatus#WARNING} / {@link TokenStatus#CRITICAL} /
     *         {@link TokenStatus#OVER_LIMIT}
     */
    public static TokenStatus status(List<Message> messages, int contextLimit) {
        double ratio = usageRatio(messages, contextLimit);
        if (ratio > 1.0) return TokenStatus.OVER_LIMIT;
        if (ratio > 0.8) return TokenStatus.CRITICAL;
        if (ratio > 0.6) return TokenStatus.WARNING;
        return TokenStatus.OK;
    }

    /**
     * 生成一行给人看的状态文本(显示在每轮答复末尾)。
     *
     * <p>状态判定用真实比例(可 OVER_LIMIT);百分比仅作视觉展示,夹在 100% 以内
     * (notes/34 D2:超限时显示 100%,但状态文字是 OVER_LIMIT,信号不丢)。
     *
     * @param messages     当前会话消息
     * @param contextLimit 上下文窗口总容量
     * @return 形如 {@code [OVER_LIMIT] ~12345 tokens (100% of 200000)} 的文本
     */
    public static String statusText(List<Message> messages, int contextLimit) {
        int tokens = estimate(messages);
        double pct = Math.min(100.0, usageRatio(messages, contextLimit) * 100);
        return String.format(Locale.ROOT, "[%s] ~%d tokens (%.1f%% of %d)",
                status(messages, contextLimit), tokens, pct, contextLimit);
    }
}
