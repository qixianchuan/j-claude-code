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
        // CRLF(HTTP/SSE 常见)行尾的 \r 必须在 feedLine 剥掉,否则会混进 data 破坏
        // JSON 解析。批次 2 核实生产两条喂行路径(BufferedReader.readLine(CRLF)、
        // split("\\r\\n|\\r|\\n",-1))都先在更上游吃掉 \r,故线上暂不可达;
        // 本用例改为钉"解析器自身也容错"这一层,断言正确期望值(不带 \r)。
        // 这是对"按错误行为固化的断言"的修正,不是削弱测试:覆盖意图(CRLF 不污染
        // data)不变,期望值从"现状"改成"正确行为"。
        SseFrameParser parser = new SseFrameParser();
        parser.feedLine("data: {\"jsonrpc\":\"2.0\"}\r");
        SseFrameParser.SseEvent ev = parser.feedLine("");
        assertEquals("{\"jsonrpc\":\"2.0\"}", ev.data());
    }

    @Test
    void carriageReturnInsideValueIsNotStripped() {
        // 只剥行尾单个 \r:内容中间的 \r 是负载的一部分,不得被全局删除(replaceAll)
        // 或误当成行尾符处理,否则会篡改 data。防止"剥离"做过头。
        SseFrameParser parser = new SseFrameParser();
        parser.feedLine("data: a\rb");
        SseFrameParser.SseEvent ev = parser.feedLine("");
        assertEquals("a\rb", ev.data());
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
