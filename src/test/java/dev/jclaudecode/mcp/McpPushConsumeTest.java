package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * MCP push consumption test (round 41 / notes/42):
 * drainPush() consumes server-initiated pushes before each RPC.
 * Notification/request both processed; empty queue is a no-op.
 */
class McpPushConsumeTest {

    @Test
    void drainPushConsumesBeforeRpc() throws Exception {
        var responses = new java.util.ArrayDeque<String>();
        responses.add("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{},\"serverInfo\":{\"name\":\"fake\",\"version\":\"1.0\"}}}");
        responses.add("{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[]}}");
        responses.add("{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"pong\"}]}}");

        var pushQueue = new java.util.ArrayDeque<String>();
        pushQueue.offer("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/updated\",\"params\":{}}");
        pushQueue.offer("{\"jsonrpc\":\"2.0\",\"id\":999,\"method\":\"tools/call\",\"params\":{}}");

        FakeTransport transport = new FakeTransport(responses, pushQueue);
        McpClient client = McpClient.connect(transport, "test");
        String result = client.callTool("echo", JsonNodeFactory.instance.objectNode());
        assertEquals("pong", result);
        assertTrue(transport.pushQueue.isEmpty(), "pushQueue should be drained");
        client.close();
    }

    private record FakeTransport(java.util.ArrayDeque<String> responses,
                                 java.util.ArrayDeque<String> pushQueue) implements dev.jclaudecode.mcp.Transport {
        public String pollPush() { return pushQueue.pollFirst(); }
        public void send(String jsonLine) {}
        public String receiveLine() { return responses.pollFirst(); }
        public void close() {}
    }
}
