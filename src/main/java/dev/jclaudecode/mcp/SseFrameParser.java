package dev.jclaudecode.mcp;

import java.util.ArrayList;
import java.util.List;

/**
 * SSE(Server-Sent Events)帧解析器(notes/20 §4.5,ADR-009):
 * 把"逐行喂进来"的输入流还原成一条条 SSE 事件。MCP 里每个事件的 data 就是一行 JSON-RPC 消息。
 *
 * <p><b>帧格式与本实现的取舍:</b>
 * <ul>
 *   <li>一帧由若干 {@code field: value} 行组成,以<b>空行</b>结束。因此必须先收到空行
 *       才能确定一帧完整——这正是 {@link #feedLine} 在帧未完成时返回 {@code null} 的原因,
 *       也是流式解析绕不开的中间态。</li>
 *   <li>{@code data:} 可以在一帧内出现多次,按出现顺序以 {@code \n} 拼接。MCP 的
 *       JSON-RPC 消息本身不含裸换行,实践中一帧只有一条 {@code data};支持多行是为了
 *       忠实于 SSE 规范,而不是为了本项目当前的数据形态。</li>
 *   <li>{@code data:} 后紧跟的一个空格按规范剥除;以 {@code :} 开头的行是注释/心跳,忽略;
 *       {@code event}/{@code data} 之外的字段({@code id}/{@code retry} 等)一律忽略,
 *       因为 MCP 只使用默认事件类型,不按 {@code event} 分派。</li>
 * </ul>
 *
 * <p><b>流结束时的残留帧(最容易踩的坑):</b>帧只在遇到空行时才产出,所以如果流在半帧处
 * 结束(末尾没有空行),最后那部分 data 会永远留在内部缓冲里。为此本类提供 {@link #flush()}
 * 把"判 + 冲"收成一个方法(审查 §1 #9,round 491):调用方在流结束时调一次即可,
 * 漏写的成本从"静默丢数据"降为"没调这个方法"(可静态发现);{@link #hasPartialFrame()}
 * 仍保留,供需要区分"确有半帧"的场景使用。
 *
 * <p>现有生产调用方都已接线:{@code HttpTransport#nextEvent} 在 EOF 处、
 * {@code HttpTransport#drainGetStream} 在读循环结束后、{@code HttpTransport#readSseForResponse}
 * 在逐行循环后各调一次(第 8 批起后者改为 {@code BufferedReader} 逐行迭代,并对末尾带
 * 换行的响应体补喂一次空行,以保持与旧 {@code split(..., -1)} 逐字等价)。
 * {@code flush()} 兜的是"末尾连换行都没有"的单帧 EOF 场景(审查 §8.7)。
 *
 * <p><b>注意本类是有状态的</b>(内部累积 data 行),一个实例只服务一条流、不可跨流复用,
 * 也不保证线程安全——不要像"纯函数"那样共享它。
 *
 * <p>与 AnthropicProvider 里的 SSE 解析刻意保持两套实现:两者事件语义不同
 * (notes/20 §4.5 决策),合并反而会让彼此的特殊分支互相污染。
 */
public final class SseFrameParser {

    /** 一个已完成的 SSE 事件:data 行为该帧的完整负载(MCP 场景下即 JSON-RPC 文本)。 */
    public record SseEvent(String data) {
    }

    private final List<String> dataLines = new ArrayList<>();
    private String eventType = "";

    /** 创建一个空白解析器,从帧边界开始接收新流的第一行。 */
    public SseFrameParser() {
    }

    /**
     * 喂一行(不含行尾符),返回解析出的完整事件;当前帧尚未完成时返回 {@code null}。
     *
     * <p>返回非 {@code null} 后内部状态已清空,可直接继续喂下一帧。
     * 本方法不抛受检异常:非法输入都被当作"可忽略的行",因为 SSE 是宽容格式,
     * 单行异常不应让整条流解析失败。
     *
     * @param line 一行原始 SSE 文本,行尾允许带 {@code \r}(CRLF 场景,自动剥除单个);
     *             内容中间的 {@code \r} 原样保留;为 {@code null} 时按空行之前的状态处理并返回 {@code null}
     * @return 本行收尾的那一帧;帧未结束、或空行但无 data 时返回 {@code null}
     */
    public SseEvent feedLine(String line) {
        if (line == null) {
            return null;
        }
        // 只剥行尾单个 \r(CRLF 行尾),不动内容中间的 \r:生产两条喂行路径
        // (BufferedReader.readLine 的 CRLF、split("\\r\\n|\\r|\\n",-1))通常已在更上游
        // 吃掉 \r,这里补的是"解析器自身也容错"这一层,避免行尾 \r 混进 data 破坏 JSON。
        // 用 endsWith + 一次 substring 而非 replaceAll,因为 \r 也可能是 data 内容,
        // 全局删除会篡改负载;同理只剥一个,内容中间及多余的 \r 都保留。
        if (line.endsWith("\r")) {
            line = line.substring(0, line.length() - 1);
        }
        if (line.isEmpty()) {
            // 空行 = 帧结束;无 data 的帧丢弃(否则会向上层吐出空消息)
            if (dataLines.isEmpty()) {
                return null;
            }
            String data = String.join("\n", dataLines);
            dataLines.clear();
            eventType = "";
            return new SseEvent(data);
        }
        if (line.startsWith(":")) {
            return null; // 注释行
        }
        int colon = line.indexOf(':');
        String field = colon < 0 ? line : line.substring(0, colon);
        String value = colon < 0 ? "" : line.substring(colon + 1);
        if (value.startsWith(" ")) {
            value = value.substring(1);
        }
        switch (field) {
            case "event" -> eventType = value;
            case "data" -> dataLines.add(value);
            default -> {
                // id/retry/未知字段:忽略
            }
        }
        return null;
    }

    /**
     * 是否处于半帧状态(已收到 data 行但还没等到结束用的空行)。
     *
     * <p>调用方主要用它判断"流结束前是否有残留帧需要冲刷"——为 {@code true} 时,
     * 最后一帧不会自己产出,需要补喂一个空行,否则数据会静默丢失。
     *
     * @return {@code true} 表示当前有未成帧的 data 残留
     */
    public boolean hasPartialFrame() {
        return !dataLines.isEmpty();
    }

    /**
     * 冲刷残帧:流结束时若仍有半帧,补喂一个空行把它产出(审查 §1 #9,round 491)。
     *
     * <p><b>为什么必须有这个方法</b>:SSE 规范里事件以空行结束,但真实 server 在
     * {@code close()} 前往往不再补那最后一个空行。此前调用方只能靠
     * {@link #hasPartialFrame()} 自己判、自己补空行 —— 而那个判断<b>全仓没有生产调用点</b>
     * (只有测试在用),于是流尾那条消息被静默丢弃,表现为"偶发丢最后一个事件"。
     * 把"判 + 冲"收成一个方法,调用方漏写的成本从"静默丢数据"降为"没调这个方法"(可静态发现)。
     *
     * <p>幂等:无残帧时返回 {@code null},连续调用不会产出重复事件。
     *
     * @return 冲刷出的事件;无残帧则 {@code null}
     */
    public SseEvent flush() {
        if (dataLines.isEmpty()) {
            return null;
        }
        return feedLine("");
    }

    /**
     * 当前帧已解析出的 {@code event:} 字段值(默认事件类型为 {@code ""})。
     *
     * <p>注意它随帧结束被清空,因此只有"半帧期间"读取才有意义。
     * MCP 不使用事件类型分派,保留读取能力仅用于调试与协议兼容。
     *
     * @return 当前帧的事件名;无则为 {@code ""}
     */
    public String eventType() {
        return eventType;
    }
}
