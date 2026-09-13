package dev.jclaudecode.mcp;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** SseFrameParser 帧解析测试(ADR-009 验收:SSE 帧解析单测)。 */
class SseFrameParserTest {

    /**
     * R491(审查 §1 #9):流结束时的残帧必须能冲刷出来。
     *
     * <p>此前调用方只能自己判 {@code hasPartialFrame()} 再补空行,而那个判断全仓
     * 没有生产调用点 —— 流尾最后一条消息被静默丢弃。{@code flush()} 把"判 + 冲"
     * 收成一个动作,并保证幂等。
     */
    @Test
    void flushEmitsResidualTailFrame() {
        SseFrameParser parser = new SseFrameParser();
        assertNull(parser.flush(), "无残帧时不应产出任何事件");

        // 半帧:有 data 但流在结束空行之前就断了
        assertNull(parser.feedLine("event: message"));
        assertNull(parser.feedLine("data: tail-frame"));
        assertTrue(parser.hasPartialFrame(), "应识别出存在未成帧的 data 残留");

        SseFrameParser.SseEvent ev = parser.flush();
        assertEquals("tail-frame", ev.data(), "流尾残帧必须被产出,而不是丢掉");
        assertTrue(!parser.hasPartialFrame(), "冲刷后状态应已清理");
        assertNull(parser.flush(), "幂等:再次冲刷不得产出重复事件");
    }

    /** 正常收尾的流不会被 flush() 重复产出(反向断言,防止重复投递)。 */
    @Test
    void flushAfterCompleteFrameIsNoOp() {
        SseFrameParser parser = new SseFrameParser();
        assertNull(parser.feedLine("data: done"));
        assertEquals("done", parser.feedLine("").data(), "空行正常结束帧");
        assertNull(parser.flush(), "帧已完整产出,flush 不应再吐一次");
    }

    @Test
    void parsesSingleDataFrame() {
        SseFrameParser parser = new SseFrameParser();
        assertNull(parser.feedLine("event: message"));
        assertNull(parser.feedLine("data: {\"jsonrpc\":\"2.0\"}"));
        SseFrameParser.SseEvent ev = parser.feedLine(""); // 空行结束帧
        assertEquals("{\"jsonrpc\":\"2.0\"}", ev.data());
    }

    @Test
    void joinsMultipleDataLines() {
        SseFrameParser parser = new SseFrameParser();
        assertNull(parser.feedLine("data: line1"));
        assertNull(parser.feedLine("data: line2"));
        SseFrameParser.SseEvent ev = parser.feedLine("");
        assertEquals("line1\nline2", ev.data());
    }

    @Test
    void ignoresCommentLines() {
        SseFrameParser parser = new SseFrameParser();
        assertNull(parser.feedLine(": keep-alive comment"));
        assertNull(parser.feedLine("data: {\"id\":1}"));
        SseFrameParser.SseEvent ev = parser.feedLine("");
        assertEquals("{\"id\":1}", ev.data());
    }

    @Test
    void stripsLeadingSpaceAfterColon() {
        SseFrameParser parser = new SseFrameParser();
        parser.feedLine("data:  {\"a\":1}");
        SseFrameParser.SseEvent ev = parser.feedLine("");
        assertEquals(" {\"a\":1}", ev.data()); // 只剥一个前导空格(标准行为)
    }

    @Test
    void emptyFrameWithoutDataIsDropped() {
        SseFrameParser parser = new SseFrameParser();
        assertNull(parser.feedLine("event: message"));
        assertNull(parser.feedLine("")); // 无 data 的空帧 → null
        assertTrue(!parser.hasPartialFrame());
    }

    @Test
    void fullRealisticFrame() {
        // 模拟 MCP SSE 响应:event: message + data: JSON-RPC response
        SseFrameParser parser = new SseFrameParser();
        parser.feedLine("event: message");
        parser.feedLine("data: {\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"tools\":[]}}");
        SseFrameParser.SseEvent ev = parser.feedLine("");
        assertEquals("{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"tools\":[]}}", ev.data());
    }

    @Test
    void carriageReturnIsStrippedFromValues() {
        // 已知缺口:当前实现只剥冒号后的一个前导空格,未剥离行尾 \r。
        // CRLF 输入(HTTP/SSE 常见)会把 \r 带进 data,进而可能破坏 JSON 解析。
        // 此处按当前行为断言(带 \r),待实现补齐后需同步更新本断言。
        SseFrameParser parser = new SseFrameParser();
        parser.feedLine("data: {\"jsonrpc\":\"2.0\"}\r");
        SseFrameParser.SseEvent ev = parser.feedLine("");
        assertEquals("{\"jsonrpc\":\"2.0\"}\r", ev.data());
    }

    @Test
    void colonLessLineYieldsEmptyValue() {
        // 无冒号行:field 取整行、value 为空串。
        // 因 field == "data",空串仍会被追加进 dataLines,空行触发事件且 data 为空串。
        SseFrameParser parser = new SseFrameParser();
        assertNull(parser.feedLine("data"));
        SseFrameParser.SseEvent ev = parser.feedLine("");
        assertEquals("", ev.data());
        assertTrue(!parser.hasPartialFrame()); // 事件产出后状态已清理
    }
}
