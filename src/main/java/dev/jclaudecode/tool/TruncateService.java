package dev.jclaudecode.tool;

/**
 * 公共输出截断服务(FR-16 / notes/06 opencode 学习):
 * 替代各工具自行截断,统一处理超限 → 截断 + 标注 + 未来可落盘给路径。
 * v0.1:内存截断 + 标注;v0.2:大输出落盘 tool-results/目录(notes/05 §2.6)。
 *
 * 为什么要有统一入口:截断策略(阈值、标注文案、未来落盘)散落在每个工具里就必然漂移,
 * 模型也会因为标注不一致而无法判断"是不是被截了"。这里收口后,{@code outputPath}
 * 字段已为 v0.2 的落盘方案预留,届时调用方无需改签名。
 */
public final class TruncateService {

    /**
     * 截断结果。
     *
     * @param content    最终内容(截断时已附带标注)
     * @param truncated  是否发生过截断
     * @param outputPath 落盘路径;v0.1 恒为 null(保留字段,供 v0.2 落盘方案使用)
     */
    public record Result(String content, boolean truncated, String outputPath) {

        /**
         * @param content 未超限的原内容
         * @return 未截断的结果
         */
        public static Result ok(String content) {
            return new Result(content, false, null);
        }

        /**
         * @param content 已按上限切好的内容(方法内追加标注)
         * @return 已截断的结果
         */
        public static Result truncated(String content) {
            return new Result(content + "\n[内容过长,已截断]", true, null);
        }
    }

    /** 默认最大输出字符数(参照 notes/05 附录B:Bash输出上限30k)。 */
    public static final long DEFAULT_MAX_CHARS = 30_000;

    private TruncateService() {
    }

    /**
     * 截断输出内容。
     *
     * <p>{@code maxChars} 会被夹到 {@link Integer#MAX_VALUE}:{@code String#substring}
     * 只接受 int,超大 maxChars 强转后变负数会抛
     * {@link StringIndexOutOfBoundsException}(审查 round 28 修复)。
     *
     * @param content  原始内容,允许为 null
     * @param maxChars 允许的最大字符数;<=0 则用默认值
     * @return 截断结果(含是否截断标记)
     */
    public static Result truncate(String content, long maxChars) {
        if (content == null) {
            return Result.ok("");
        }
        long limit = Math.min(maxChars > 0 ? maxChars : DEFAULT_MAX_CHARS, Integer.MAX_VALUE);
        if (content.length() <= limit) {
            return Result.ok(content);
        }
        return Result.truncated(content.substring(0, (int) limit));
    }
}
