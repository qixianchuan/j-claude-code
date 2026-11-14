package dev.jclaudecode.net;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 超时配置(notes/335):默认值、环境变量覆盖、非法值回退且不崩。 */
class TimeoutsTest {

    @Test
    void defaultsAreSane() {
        assertEquals(30_000L, Timeouts.readEnvFrom(Map.of(), "JCC_API_CONNECT_TIMEOUT_MS",
                Timeouts.DEFAULT_CONNECT_MS));
        assertEquals(600_000L, Timeouts.DEFAULT_RESPONSE_MS, "沿用既有 10 分钟行为");
        assertEquals(120_000L, Timeouts.DEFAULT_IDLE_MS);
        assertEquals(120_000L, Timeouts.DEFAULT_STDIO_MS);
    }

    @Test
    void envOverridesDefault() {
        assertEquals(5_000L, Timeouts.readEnvFrom(
                Map.of("JCC_API_CONNECT_TIMEOUT_MS", "5000"), "JCC_API_CONNECT_TIMEOUT_MS", 30_000L));
        assertEquals(7L, Timeouts.readEnvFrom(
                Map.of("JCC_API_IDLE_TIMEOUT_MS", " 7 "), "JCC_API_IDLE_TIMEOUT_MS", 120_000L),
                "允许空白并 strip");
    }

    @Test
    void invalidValuesFallBackToDefault() {
        long def = 30_000L;
        assertEquals(def, Timeouts.readEnvFrom(Map.of("K", "abc"), "K", def), "非法数字回退");
        assertEquals(def, Timeouts.readEnvFrom(Map.of("K", "   "), "K", def), "空串回退");
        assertEquals(def, Timeouts.readEnvFrom(Map.of("K", "-1"), "K", def), "负数回退");
        assertEquals(def, Timeouts.readEnvFrom(Map.of(), "K", def), "未配置回退");
    }

    @Test
    void zeroIsAcceptedAsDisableSwitch() {
        // "0 = 禁用"只对 idleMillis()/stdioMillis() 成立:它们的下游把 0 当"不设超时"
        // (IdleGuard.wrap 的 <=0 原样返回裸流、StdioTransport 的 timeout<=0 走直读)。
        // 绝不能把这语义外推到 connectMillis()/responseMillis():那两档的 0 会成为
        // Duration.ZERO 交给 JDK 的 connectTimeout()/timeout(),在构造期直接抛
        // IllegalArgumentException(见 TimeoutsConnectResponseBoundaryTest)。通用解析按档区分。
        assertEquals(0L, Timeouts.readEnvFrom(Map.of("K", "0"), "K", 30_000L),
                "0 = 禁用 仅适用于 idle/stdio 这类键;非 connect/response 键须原样放行");
    }
}
