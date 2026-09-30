package dev.jclaudecode.net;

import java.util.Map;

/**
 * 网络超时统一配置(notes/335,学自 soloncode-ref 的 {@code GeneralGroupDo.*Retries} 与
 * {@code UPDATE_LOG 4.22 internalStream};零依赖,只读环境变量)。
 *
 * <p><b>为什么拆三档</b>:改造前只有一档 {@code .timeout(10min)},而它只保护到"响应头回来"——
 * 一旦 SSE 流开始、网关卡在中途不再推数据,这一档就彻底失效,进程永久挂住。
 * 故按"连接 / 等响应头 / 流内空闲"三档分开配置,各自有默认值。</p>
 *
 * <p><b>环境变量</b>(毫秒;非法值回退默认并告警,不因配错而崩):
 * <ul>
 *   <li>{@code JCC_API_CONNECT_TIMEOUT_MS} —— 建连,默认 30000</li>
 *   <li>{@code JCC_API_RESPONSE_TIMEOUT_MS} —— 等响应头,默认 600000(沿用既有的 10 分钟)</li>
 *   <li>{@code JCC_API_IDLE_TIMEOUT_MS} —— 流内最长无数据时间(SSE 与网页抓取共用),默认 120000;{@code <=0} 关闭</li>
 *   <li>{@code JCC_MCP_STDIO_TIMEOUT_MS} —— MCP stdio 读一行的最长等待,默认 120000;{@code <=0} 关闭</li>
 * </ul>
 */
public final class Timeouts {

    /** 建连超时默认 30s。 */
    public static final long DEFAULT_CONNECT_MS = 30_000L;
    /** 等响应头默认 10 分钟(与改造前逐字一致的既有行为)。 */
    public static final long DEFAULT_RESPONSE_MS = 600_000L;
    /** 流内空闲默认 2 分钟。 */
    public static final long DEFAULT_IDLE_MS = 120_000L;
    /** MCP stdio 读行默认 2 分钟。 */
    public static final long DEFAULT_STDIO_MS = 120_000L;

    private Timeouts() {
    }

    public static long connectMillis() {
        return readEnv("JCC_API_CONNECT_TIMEOUT_MS", DEFAULT_CONNECT_MS);
    }

    public static long responseMillis() {
        return readEnv("JCC_API_RESPONSE_TIMEOUT_MS", DEFAULT_RESPONSE_MS);
    }

    public static long idleMillis() {
        // 与 stdioMillis 同款接缝:系统属性优先。JVM 内改不了环境变量,而"服务端发完
        // 响应头再停住"这条路径必须能测 —— 没有接缝就只能真等 120 秒。
        // 用者已不止 LLM 的 SSE:WebFetch / WebSearch 也接了看门狗(见各自源码)。
        String prop = System.getProperty("jcc.api.idle.timeout.ms");
        if (prop != null && !prop.isBlank()) {
            try {
                long v = Long.parseLong(prop.strip());
                if (v >= 0) {
                    return v;
                }
            } catch (NumberFormatException ignored) {
                // 拼错就回退环境变量/默认值,与既有 env 解析口径一致
            }
        }
        return readEnv("JCC_API_IDLE_TIMEOUT_MS", DEFAULT_IDLE_MS);
    }

    /**
     * MCP stdio 读超时。
     *
     * <p>系统属性 {@code jcc.mcp.stdio.timeout.ms} 优先于环境变量(与
     * {@code -Djcc.trust.file} 同款接缝):JVM 内无法改环境变量,而"读超时后通道失效"
     * 这条路径必须能测 —— 那正是审查 §2.9 修的缺陷,没有接缝就只能靠等 120 秒。
     *
     * @return 超时毫秒数;{@code <= 0} 表示不设超时(阻塞到有输出为止)
     */
    public static long stdioMillis() {
        String prop = System.getProperty("jcc.mcp.stdio.timeout.ms");
        if (prop != null && !prop.isBlank()) {
            try {
                long v = Long.parseLong(prop.strip());
                if (v >= 0) {
                    return v;
                }
            } catch (NumberFormatException ignored) {
                // 拼错就回退环境变量/默认值,与既有 env 解析口径一致
            }
        }
        return readEnv("JCC_MCP_STDIO_TIMEOUT_MS", DEFAULT_STDIO_MS);
    }

    /** 测试接缝:注入环境变量表。 */
    static long readEnvFrom(Map<String, String> env, String key, long def) {
        String raw = env.get(key);
        if (raw == null || raw.isBlank()) {
            return def;
        }
        try {
            long v = Long.parseLong(raw.strip());
            if (v < 0) {
                return def;
            }
            return v;
        } catch (NumberFormatException e) {
            System.err.println("[警告] 环境变量 " + key + " 不是合法毫秒数,回退默认 " + def + ": " + raw);
            return def;
        }
    }

    private static long readEnv(String key, long def) {
        return readEnvFrom(System.getenv(), key, def);
    }
}
