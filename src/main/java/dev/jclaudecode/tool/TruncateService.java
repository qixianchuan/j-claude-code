package dev.jclaudecode.tool;

import java.nio.file.Path;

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
     * 将绝对路径转为相对于 cwd 的可读路径(notes/39 D2):
     * 若 fullPath 在 cwd 下→返回相对路径;否则保留绝对路径。
     *
     * @param fullPath 完整绝对路径
     * @param cwd      当前工作目录
     * @return 相对路径字符串;cwd 为 null 时返回绝对路径
     */
    public static String relativePath(Path fullPath, Path cwd) {
        if (fullPath == null) return "";
        if (cwd == null) return fullPath.toString();
        try {
            return cwd.relativize(fullPath).toString();
        } catch (IllegalArgumentException e) {
            // 跨盘符(Win C:→D:)无法 relativize,保留绝对路径
            return fullPath.toString();
        }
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
        return Result.truncated(safeCut(content, (int) limit));
    }

    /**
     * R542(P2-4)：按字符数截断时不把代理对劈开。
     *
     * <p>实测证据：截“10 个 x + 1 个 emoji + tail”到 limit=11 时，旧实现留下一个
     * **孤立高位代理**，且 {@code String.canEncode}=false —— 这段文本会作为 tool_result 写进会话
     * 并再次序列化发出，Jackson/BodyPublishers 以替换符兜掉，模型看到的是乱码，“截断处是
     * 完整语义边界”的契约已破。仓库里还有多处同形 {@code substring}（steer 截断、Grep/RepoMap 预览
     * 等），均改走本函数。
     *
     * @param s     原文（可为 null，按空串处理）
     * @param limit 保留的最大字符数
     * @return 不拆代理对的前缀
     */
    public static String safeCut(String s, int limit) {
        if (s == null) {
            return "";
        }
        int cut = Math.max(0, Math.min(limit, s.length()));
        if (cut > 0 && cut < s.length()
                && Character.isHighSurrogate(s.charAt(cut - 1))
                && Character.isLowSurrogate(s.charAt(cut))) {
            cut--; // 回退：整个代理对要么整体保留要么整体丢弃，不留半个
        }
        return s.substring(0, cut);
    }

    /**
     * 按字符数**保留尾部**时同样不拆代理对（与 {@link #safeCut} 对偶）。
     *
     * <p>“输出太长只留末尾”是另一个方向（验证日志、后台任务输出、工具结果尾部）：
     * 若切点落在代理对中间，留下的开头会是半个**低位**代理，同样不可编码。
     * R546 的纪律扫描抓到一处（{@code TestsPassValidator.tail}）—— 形式不同、病根同一个。
     *
     * @param s    原文（null 按空串处理）
     * @param keep 保留的最大字符数
     * @return 不拆代理对的后缀
     */
    public static String safeTail(String s, int keep) {
        if (s == null || keep <= 0) {
            return "";
        }
        if (s.length() <= keep) {
            return s;
        }
        int from = s.length() - keep;
        if (from > 0 && from < s.length()
                && Character.isHighSurrogate(s.charAt(from - 1))
                && Character.isLowSurrogate(s.charAt(from))) {
            from++; // 向前多舍一个：不要把代理对的后半单独留在开头
        }
        return s.substring(from);
    }
}
