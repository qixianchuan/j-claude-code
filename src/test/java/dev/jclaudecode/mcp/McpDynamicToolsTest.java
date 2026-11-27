package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Deque;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R469/470:tools/list_changed 消费——推送驱动清单刷新与回调;refreshTools 重拉;
 * close 后 alive()=false(死连接判断)。
 */
class McpDynamicToolsTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 脚本化传输:receiveLine 按预置序列应答;pollPush 从独立推送队列弹。 */
    private static final class ScriptedTransport implements Transport {
        final Deque<String> responses = new ArrayDeque<>();
        final Deque<String> pushes = new ArrayDeque<>();
        final java.util.List<String> sent = new java.util.ArrayList<>();

        @Override
        public void send(String jsonLine) {
            sent.add(jsonLine);
        }

        @Override
        public String receiveLine() throws IOException {
            String line = responses.poll();
            if (line == null) {
                throw new IOException("脚本响应耗尽");
            }
            return line;
        }

        @Override
        public String pollPush() {
            return pushes.poll();
        }

        @Override
        public void close() {
        }
    }

    private static String response(int id, String resultJson) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":" + resultJson + "}";
    }

    private static String toolsListJson(String... names) {
        StringBuilder sb = new StringBuilder("{\"tools\":[");
        for (int i = 0; i < names.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"name\":\"").append(names[i])
                    .append("\",\"description\":\"d\",\"inputSchema\":{\"type\":\"object\"}}");
        }
        return sb.append("]}").toString();
    }

    @Test
    void listChangedNotificationRefreshesToolsAndFiresCallback() throws Exception {
        ScriptedTransport transport = new ScriptedTransport();
        // 握手序列:initialize → tools/list(echo)
        transport.responses.add(response(1,
                "{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{\"tools\":{}},"
                        + "\"serverInfo\":{\"name\":\"t\",\"version\":\"1\"}}"));
        transport.responses.add(response(2, toolsListJson("echo")));
        McpClient client = McpClient.connect(transport, "t");
        assertEquals(1, client.tools().size());
        assertEquals("echo", client.tools().get(0).name());

        // server 推送 list_changed;随后 tools/list 返回新表
        transport.pushes.add("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/tools/list_changed\"}");
        transport.responses.add(response(3, toolsListJson("echo", "newTool")));

        int[] fired = {0};
        client.onToolsChanged(() -> fired[0]++);

        client.drainPush();

        assertEquals(2, client.tools().size(), "推送消费后清单应刷新");
        assertEquals("newTool", client.tools().get(1).name());
        assertEquals(1, fired[0], "变更回调应触发一次");

        // refreshTools 直调亦可重拉
        transport.responses.add(response(4, toolsListJson("solo")));
        assertEquals(1, client.refreshTools().size());
        assertEquals("solo", client.tools().get(0).name());
    }

    @Test
    void notificationCallbackFailureDoesNotInterruptToolCall() throws Exception {
        ScriptedTransport transport = new ScriptedTransport();
        transport.responses.add(response(1,
                "{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{\"tools\":{}}}"));
        transport.responses.add(response(2, toolsListJson("echo")));
        try (McpClient client = McpClient.connect(transport, "t")) {
            transport.pushes.add("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/tools/list_changed\"}");
            transport.responses.add(response(3, toolsListJson("echo", "newTool")));
            transport.responses.add(response(4, "{\"content\":[{\"type\":\"text\",\"text\":\"ok\"}]}"));
            client.onToolsChanged(() -> {
                throw new IllegalStateException("观察者暂时不可用");
            });

            assertEquals("ok", client.callTool("echo", MAPPER.createObjectNode()));
            assertEquals("newTool", client.tools().get(1).name());
        }
    }

    @Test
    void aliveReflectsCloseState() throws Exception {
        ScriptedTransport transport = new ScriptedTransport();
        transport.responses.add(response(1,
                "{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{\"tools\":{}},"
                        + "\"serverInfo\":{\"name\":\"t\",\"version\":\"1\"}}"));
        transport.responses.add(response(2, toolsListJson("echo")));
        McpClient client = McpClient.connect(transport, "t");
        assertTrue(client.alive(), "连接期应为 alive");
        client.close();
        assertEquals(false, client.alive(), "close 后应为死连接");
    }
}
