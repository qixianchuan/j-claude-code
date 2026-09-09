package dev.jclaudecode.mcp;

import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;

/**
 * OAuthTrigger 编排边界测试(notes/177 D1):
 * 超时路径(awaitCode 用极小 timeout)→ IOException 含"超时"。
 * 401→授权全链路依赖浏览器交互,单测不现实,留真机验证(notes/177 D3)。
 */
class OAuthTriggerTest {

    @Test
    void runTimesOutAndThrows() {
        // 极小超时(20ms):awaitCode 必超时 → IOException 含"超时"
        IOException ex = assertThrows(IOException.class,
                () -> OAuthTrigger.run("https://auth.example.com/authorize",
                        "https://auth.example.com/token", "my-client", 20L),
                "授权超时应抛 IOException");
        assertTrue(ex.getMessage().contains("超时"),
                "IOException 应含'超时'(notes/177 D1): " + ex.getMessage());
    }
}
