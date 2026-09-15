package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 审查 §3.3(round 508):MCP 会话过期(404)必须自愈 —— 清会话、重握手、重试一次。
 *
 * <p>此前 {@code SessionExpiredException} 全仓<b>无捕获点</b>:server 重启或会话 TTL 到期后
 * 每次调用都失败,恢复手段只剩重启 CLI。
 */
class SessionExpirySelfHealTest {

    /** 包装 {@link FeedbackTransport}:第一次 tools/call 抛会话过期,之后恢复正常。 */
    private static final class ExpiringOnceTransport implements Transport {
        final FeedbackTransport inner = new FeedbackTransport();
        boolean expired;

        @Override
        public void send(String jsonLine) {
            inner.send(jsonLine);
        }

        @Override
        public String receiveLine() throws IOException {
            String last = inner.sent.get(inner.sent.size() - 1);
            if (!expired && last.contains("\"tools/call\"")) {
                expired = true;
                throw new HttpTransport.SessionExpiredException("会话已过期(404),需重新 Initialize");
            }
            return inner.receiveLine();
        }

        @Override
        public void close() {
            inner.close();
        }

        /** 只数 method 恰为 initialize 的请求(排除 notifications/initialized)。 */
        long initializeCount() {
            return inner.sent.stream().filter(s -> {
                try {
                    return "initialize".equals(
                            FeedbackTransport.MAPPER.readTree(s).path("method").asText());
                } catch (Exception e) {
                    return false;
                }
            }).count();
        }
    }

    @Test
    void sessionExpiryTriggersRehandshakeAndRetry() throws Exception {
        ExpiringOnceTransport transport = new ExpiringOnceTransport();
        McpClient client = McpClient.connect(transport, "fake");

        String result = client.callTool("echo",
                JsonNodeFactory.instance.objectNode().put("text", "hi"));

        assertEquals("echo:hi", result, "会话过期后应重握手并重试成功,而不是把异常抛给调用方");
        assertEquals(2, transport.initializeCount(),
                "会话过期后应重新 initialize(清掉过期会话 + 协商新会话): "
                        + transport.inner.sent);
    }
}
