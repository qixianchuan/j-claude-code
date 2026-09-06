package dev.jclaudecode.mcp;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** SseFrameParser 帧解析测试(ADR-009 验收:SSE 帧解析单测)。 */
class SseFrameParserTest {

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
}
