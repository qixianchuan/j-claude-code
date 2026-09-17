package dev.jclaudecode.mcp;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 审查 §4.1(round 512):握手协商出的协议版本必须真正告知传输层。
 *
 * <p><b>回归背景</b>:{@code McpClient.handshake} 里 {@code negotiated} 赋完就再没人读,
 * 而 {@code HttpTransport.setSession} 全仓无调用方 —— {@code protocolVersion} 字段恒为
 * {@code null},于是 {@code rawPost} 与 GET 建流两处"非空才发 {@code MCP-Protocol-Version}"
 * 的分支从未生效(等于死代码)。Streamable HTTP 规范要求 initialize 之后每个请求都带该头。
 */
class ProtocolVersionNegotiationTest {

    /** 记录 setProtocolVersion 调用的假传输(其余行为复用 FeedbackTransport)。 */
    private static final class RecordingTransport implements Transport {

        final FeedbackTransport inner = new FeedbackTransport();
        String version;
        int calls;

        @Override
        public void send(String jsonLine) {
            inner.send(jsonLine);
        }

        @Override
        public String receiveLine() throws java.io.IOException {
            return inner.receiveLine();
        }

        @Override
        public void close() {
            inner.close();
        }

        @Override
        public void setProtocolVersion(String version) {
            this.version = version;
            this.calls++;
        }
    }

    @Test
    void handshakePassesNegotiatedVersionToTransport() throws Exception {
        RecordingTransport transport = new RecordingTransport();

        McpClient.connect(transport, "fake");

        assertEquals(1, transport.calls, "握手应把协商结果告知传输层一次");
        assertEquals("2025-03-26", transport.version,
                "应取服务端应答里的协议版本(FeedbackTransport 固定返回 2025-03-26)");
    }
}
