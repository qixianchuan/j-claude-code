package dev.jclaudecode.net;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 批次 2 A 路 F2:connect/response 两档的 {@code 0} 不能直达 JDK {@link Duration}。
 *
 * <p>缺陷:{@code readEnvFrom} 把 {@code 0} 原样放行,而 {@code connectMillis()} /
 * {@code responseMillis()} 的调用点(两家 Provider / WebFetch / WebSearch / OAuth /
 * ModelDiscovery / HttpTransport,共 8+4 处)一律写 {@code Duration.ofMillis(v)} 再交给
 * {@code HttpClient.Builder.connectTimeout} 或 {@code HttpRequest.Builder.timeout}。
 * {@code Duration.ZERO} 会被 JDK 拒收并抛 {@code IllegalArgumentException: Invalid duration: PT0S},
 * 于构造期直接崩 —— 与类注释"非法值回退默认并告警,不因配错而崩"矛盾。
 *
 * <p>{@code 0} 的"禁用"语义<b>只</b>对 {@code idleMillis()} / {@code stdioMillis()} 成立
 * (下游 {@code IdleGuard.wrap} 的 {@code <=0} 原样返回、{@code StdioTransport} 的
 * {@code timeout<=0} 走直读),本类同时钉住这条边界,防止归一外推把禁用开关抹掉。
 *
 * <p>用 {@link Timeouts#readEnvFrom(Map, String, long)} 这个既有"注入环境变量表"的测试接缝
 * 覆盖边界矩阵:JVM 内改不了 {@code System.getenv()},而这条接缝正是四个出口方法唯一的解析出口。
 */
class TimeoutsConnectResponseBoundaryTest {

    private static final String CONNECT_KEY = "JCC_API_CONNECT_TIMEOUT_MS";
    private static final String RESPONSE_KEY = "JCC_API_RESPONSE_TIMEOUT_MS";

    /**
     * 测试侧独立钉住的"合理上限"(10 分钟):刻意不引用生产侧的具名常量 ——
     * 否则生产把上限调回 {@code Long.MAX_VALUE} 时,断言 {@code v <= 上限} 仍恒成立,
     * 退化成"零命中式假绿"(与 {@code TimeoutsTest} 硬编码 120000 期望值同款取舍)。
     */
    private static final long SANE_UPPER_BOUND_MS = 600_000L;

    /**
     * 边界矩阵:connect/response 的 {@code 0} / 负数 / 非法字符串 / 空串一律回退本档默认值,
     * 且把出口值交给 JDK 的两个超时装配点都不抛。
     *
     * <p>修复前:{@code "0"} 返回 {@code 0} → 断言"应为默认值"失败,且
     * {@code Duration.ZERO} 交给 {@code connectTimeout}/{@code timeout} 直接抛 —— 精确复现缺陷。
     */
    @Test
    void connectAndResponseIllegalValuesFallBackToDefaultAndNeverCrashJdkDuration() {
        assertBoundaryMatrix(CONNECT_KEY, Timeouts.DEFAULT_CONNECT_MS);
        assertBoundaryMatrix(RESPONSE_KEY, Timeouts.DEFAULT_RESPONSE_MS);
    }

    private static void assertBoundaryMatrix(String key, long def) {
        for (String raw : new String[]{"0", "-1", "-99999", "abc", "12x", "  "}) {
            long v = Timeouts.readEnvFrom(Map.of(key, raw), key, def);
            // 下游正是 8+4 个调用点的装配方式,不能只断言"返回值合理"而不真正过一遍 JDK。
            assertAll(key + "=" + raw,
                    () -> assertEquals(def, v,
                            key + " 的非法值(含 0)必须回退本档默认值,不得把 0 交给 Duration"),
                    () -> assertDoesNotThrow(() -> {
                        HttpClient.newBuilder().connectTimeout(Duration.ofMillis(v));
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1/"))
                                .timeout(Duration.ofMillis(v));
                    }, "出口值交给 JDK Duration 不得在构造期抛异常")
            );
        }
    }

    /** 正数原样透传:归一不能"矫枉过正"把合法覆盖也吃掉。 */
    @Test
    void connectAndResponsePositiveValuesAreUntouched() {
        assertEquals(5000L, Timeouts.readEnvFrom(Map.of(CONNECT_KEY, "5000"),
                CONNECT_KEY, Timeouts.DEFAULT_CONNECT_MS));
        assertEquals(1234L, Timeouts.readEnvFrom(Map.of(RESPONSE_KEY, " 1234 "),
                RESPONSE_KEY, Timeouts.DEFAULT_RESPONSE_MS), "允许空白并 strip");
    }

    /** 缺陷本体对照:证明 {@code 0} 直达 JDK Duration 确实是致命值,归一不是可有可无。 */
    @Test
    void zeroDirectlyGivenToJdkDurationIsFatal() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> HttpClient.newBuilder().connectTimeout(Duration.ofMillis(0)));
        assertTrue(ex.getMessage().contains("PT0S"), ex.getMessage());
        assertThrows(IllegalArgumentException.class,
                () -> HttpRequest.newBuilder(URI.create("http://127.0.0.1/"))
                        .timeout(Duration.ofMillis(0)));
    }

    /**
     * 反向边界:{@code 0} 对 idle/stdio 仍是"禁用",不能被 connect/response 的归一外推抹掉。
     * 修复前后都应绿。
     */
    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void idleAndStdioZeroRemainDisableSwitch() {
        String prevIdle = System.getProperty("jcc.api.idle.timeout.ms");
        String prevStdio = System.getProperty("jcc.mcp.stdio.timeout.ms");
        try {
            System.setProperty("jcc.api.idle.timeout.ms", "0");
            System.setProperty("jcc.mcp.stdio.timeout.ms", "0");
            assertEquals(0L, Timeouts.idleMillis(), "idle 的 0 = 不启用空闲看门狗");
            assertEquals(0L, Timeouts.stdioMillis(), "stdio 的 0 = 不设读行超时");

            InputStream raw = new ByteArrayInputStream(new byte[0]);
            assertSame(raw, IdleGuard.wrap(raw, Timeouts.idleMillis()),
                    "idle=0 时 IdleGuard 必须原样返回裸流(零开销、不启用看门狗)");

            // 通用解析接缝:非 connect/response 的键,0 仍被接受(禁用开关)
            assertEquals(0L, Timeouts.readEnvFrom(Map.of("JCC_API_IDLE_TIMEOUT_MS", "0"),
                    "JCC_API_IDLE_TIMEOUT_MS", Timeouts.DEFAULT_IDLE_MS));
            assertEquals(0L, Timeouts.readEnvFrom(Map.of("JCC_MCP_STDIO_TIMEOUT_MS", "0"),
                    "JCC_MCP_STDIO_TIMEOUT_MS", Timeouts.DEFAULT_STDIO_MS));
        } finally {
            restore("jcc.api.idle.timeout.ms", prevIdle);
            restore("jcc.mcp.stdio.timeout.ms", prevStdio);
        }
    }

    /**
     * 批次 5 B1(OPEN-ITEMS §2.2):idle/stdio 看门狗超时必须有<b>有限上限</b>。
     *
     * <p>缺陷:解析层把 {@code Long.parseLong} 的合法结果原样放行,{@code Long.MAX_VALUE}
     * 会一路返回到 {@link IdleGuard#wrap(java.io.InputStream, long)} 的 {@code limitMillis},
     * 于是看门狗判据 {@code idleMillis() >= limitMillis()} <b>永不成立</b>,空闲超时分支实质
     * 失效(批次 2 C 路实测:30 条不 close 的流在 {@code idle=MAX} 时 30/30 永久滞留、
     * 底层流 0 次关闭)。当前 5 个 wrap 调用点都有 close 收尾、无真实泄漏,但"唯一保险丝
     * 可被配置成失效"是必须补的边界缺口。
     *
     * <p>本用例钉出口:无论配成 {@code 0 / -1 / 非法 / Long.MAX_VALUE / 超大值},两个出口
     * 的返回值都必须落在 {@code [0, SANE_UPPER_BOUND_MS]},且能安全交给下游装配。
     * 修复前 {@code Long.MAX_VALUE} 与超大值会精确变红(超范围,且连 {@link Duration} 都构造不出)。
     */
    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void idleAndStdioWatchdogTimeoutIsClampedToFiniteUpperBound() {
        String prevIdle = System.getProperty("jcc.api.idle.timeout.ms");
        String prevStdio = System.getProperty("jcc.mcp.stdio.timeout.ms");
        try {
            for (String raw : new String[]{"0", "-1", "abc", "12x",
                    Long.toString(Long.MAX_VALUE), "99999999999999"}) {
                System.setProperty("jcc.api.idle.timeout.ms", raw);
                System.setProperty("jcc.mcp.stdio.timeout.ms", raw);
                long idle = Timeouts.idleMillis();
                long stdio = Timeouts.stdioMillis();
                assertAll("配置=" + raw,
                        () -> assertTrue(idle >= 0 && idle <= SANE_UPPER_BOUND_MS,
                                "idleMillis 必须落在 [0, 上限],实际 " + idle),
                        () -> assertTrue(stdio >= 0 && stdio <= SANE_UPPER_BOUND_MS,
                                "stdioMillis 必须落在 [0, 上限],实际 " + stdio),
                        // 下游装配不能因超大值溢出/抛异常(修复前 MAX 连 Duration.ofMillis 都过不了)
                        () -> assertDoesNotThrow(() -> Duration.ofMillis(idle),
                                "钳制后的值必须能安全装配,不得溢出"),
                        () -> assertDoesNotThrow(() -> Duration.ofMillis(stdio),
                                "钳制后的值必须能安全装配,不得溢出"),
                        // 上限保险丝不能把 0 的"禁用"语义改写掉(见既有 idleAndStdioZeroRemainDisableSwitch)
                        () -> {
                            if ("0".equals(raw)) {
                                assertEquals(0L, idle, "idle 的 0 必须保持禁用语义");
                                assertEquals(0L, stdio, "stdio 的 0 必须保持禁用语义");
                            }
                        });
            }
        } finally {
            restore("jcc.api.idle.timeout.ms", prevIdle);
            restore("jcc.mcp.stdio.timeout.ms", prevStdio);
        }
    }

    /**
     * 下游 {@code IdleGuard.wrap} 行为正常:被钳回的有限正值必须仍能<b>启用</b>看门狗
     * (而不是被当成禁用而原样返回)。与既有"0 原样返回裸流"的用例互补,不重复。
     * 包出的流立即 close,让看门狗线程随即退出,避免测试残留线程。
     */
    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void clampedValueStillEnablesIdleGuard() throws java.io.IOException {
        String prevIdle = System.getProperty("jcc.api.idle.timeout.ms");
        try {
            System.setProperty("jcc.api.idle.timeout.ms", Long.toString(Long.MAX_VALUE));
            long idle = Timeouts.idleMillis();
            assertTrue(idle > 0 && idle <= SANE_UPPER_BOUND_MS,
                    "MAX 应被钳回有限正值,实际 " + idle);
            InputStream raw = new ByteArrayInputStream(new byte[0]);
            InputStream guarded = IdleGuard.wrap(raw, idle);
            try {
                assertNotSame(raw, guarded, "有限正值必须启用看门狗,不能被当成禁用");
            } finally {
                guarded.close();
            }
        } finally {
            restore("jcc.api.idle.timeout.ms", prevIdle);
        }
    }

    private static void restore(String key, String prev) {
        if (prev == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, prev);
        }
    }
}
