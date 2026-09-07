package dev.jclaudecode.loop;

import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;

import java.util.List;

/**
 * Token 估算工具(notes/09/10 学习):粗估消息列表的 token 数,用于压缩触发判断与上下文占用显示。
 *
 * <p><b>这是估算,不是精确计数</b>:实现上没有接真正的 tokenizer(那需要引入模型侧的词表),
 * 而是把消息序列化成 JSON 后按 {@code 字符数 / 4.0} 折算(见 {@code CHARS_PER_TOKEN})。
 * 该经验法则来自英文语料,对中文严重失真:一个 CJK 字符在主流 tokenizer 下通常要 1~2 个 token,
 * 而这里只算 0.25~0.5 个,<b>即中文内容被低估约 3~6 倍</b>。
 *
 * <p>后果必须知道:{@link #estimate} 偏低意味着 {@link AutoCompactor#needsCompaction} 会<b>偏晚</b>触发,
 * 中文会话可能在真正贴满窗口后才开始压缩,甚至先撞上 API 的上下文报错。
 * 因此本类只适合做"趋势与阈值"判断,不要拿它的数字去做计费或硬截断。
 */
public final class TokenEstimator {

    /**
     * 每 token 折算的字符数(英文经验法则)。
     *
     * <p>注意方向:这个系数对中文是<b>偏乐观</b>(低估)而非保守。中文 1 字通常占 1~2 个 token,
     * 按 4 字符/token 只算到 0.25~0.5 个,低估约 3~6 倍,详见类注释。
     */
    private static final double CHARS_PER_TOKEN = 4.0;

    private TokenEstimator() {
    }

    /**
     * 估算消息列表的 token 数:把每条消息序列化成 JSON,按字符总数折算。
     *
     * <p>用序列化后的 JSON 而不是纯文本,是为了把 role、tool_use 的 id/name 与参数名等结构性开销
     * 也算进去 —— 这些在真实请求里同样占 token。
     *
     * @param messages 待估算的消息列表
     * @return 估算 token 数(向上取整);中文内容会显著低估
     */
    public static int estimate(List<Message> messages) {
        long chars = 0;
        for (Message m : messages) {
            chars += m.toJsonNode().toString().length();
        }
        return (int) Math.ceil(chars / CHARS_PER_TOKEN);
    }

    /**
     * 单条消息的 token 估算,折算方式与 {@link #estimate} 一致(用于压缩时逐条累加预算)。
     *
     * @param message 待估算的消息
     * @return 估算 token 数(向上取整)
     */
    public static int estimateMessage(Message message) {
        return (int) Math.ceil(message.toJsonNode().toString().length() / CHARS_PER_TOKEN);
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
     * @return 0.0~1.0 的占用比例(超过 1.0 也会被夹成 1.0)
     */
    public static double usageRatio(List<Message> messages, int contextLimit) {
        if (contextLimit <= 0) return 0;
        return Math.min(1.0, (double) estimate(messages) / contextLimit);
    }

    /** token 警告状态(notes/05b PDF ch19.1:60%/80%/100%)。 */
    public enum TokenStatus {
        OK,         // <60%
        WARNING,    // 60-80%
        CRITICAL,   // 80-100%
        OVER_LIMIT  // >100%(当前不可达,原因见 status 的注释)
    }

    /**
     * 判定 token 警告等级(notes/05b PDF ch19.1 的 60%/80%/100% 三档)。
     *
     * <p>注意:由于 {@link #usageRatio} 把比例夹在 1.0 以内,{@link TokenStatus#OVER_LIMIT} 实际上
     * 永远不会返回 —— 真正超限也只会表现为 {@link TokenStatus#CRITICAL}。保留该枚举值是为了
     * 语义完整与后续修复,不要依赖它做分支。
     *
     * @param messages     待估算的消息列表
     * @param contextLimit 上下文窗口总容量
     * @return {@link TokenStatus#OK} / {@link TokenStatus#WARNING} / {@link TokenStatus#CRITICAL}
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
     * <p>百分比取自 {@link #usageRatio},因此同样被夹在 100% 以内;真实超限时也只能看到 100%。
     *
     * @param messages     当前会话消息
     * @param contextLimit 上下文窗口总容量
     * @return 形如 {@code [WARNING] ~12345 tokens (62% of 200000)} 的文本
     */
    public static String statusText(List<Message> messages, int contextLimit) {
        int tokens = estimate(messages);
        double pct = usageRatio(messages, contextLimit) * 100;
        return String.format("[%s] ~%d tokens (%.0f%% of %d)",
                status(messages, contextLimit), tokens, pct, contextLimit);
    }
}
