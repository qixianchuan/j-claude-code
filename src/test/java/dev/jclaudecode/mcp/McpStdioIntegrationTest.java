package dev.jclaudecode.mcp;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 真实 stdio 全链路集成测试:spawn 子 JVM 跑 FakeMcpServer,走完整握手+调用(notes/15 §3 真机验证)。 */
class McpStdioIntegrationTest {

    @Test
    void connectsToRealServerProcessAndCallsTool() throws Exception {
        String javaBin = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name", "").toLowerCase().contains("win") ? "java.exe" : "java").toString();
        String classpath = System.getProperty("java.class.path");
        StdioTransport transport = new StdioTransport(
                List.of(javaBin, "-cp", classpath, FakeMcpServer.class.getName()));

        try (McpClient client = McpClient.connect(transport, "fake-server")) {
            assertEquals("fake-server", client.serverName());
            assertEquals(1, client.tools().size());
            assertEquals("echo", client.tools().get(0).name());
            // 描述与 inputSchema 透传
            assertEquals("echo text", client.tools().get(0).description());

            String result = client.callTool("echo",
                    JsonNodeFactory.instance.objectNode().put("text", "hello-integration"));

            assertEquals("echo:hello-integration", result);
        }
    }
}