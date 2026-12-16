package dev.jclaudecode.net;

import java.util.Map;
import java.util.Set;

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
 *   <li>{@code JCC_API_IDLE_TIMEOUT_MS} —— 流内最长无数据时间(SSE、网页抓取、MCP HTTP POST 与 OAuth/模型列表响应体共用),默认 120000;{@code <=0} 关闭</li>
 *   <li>{@code JCC_MCP_STDIO_TIMEOUT_MS} —— MCP stdio 读一行的最长等待,默认 120000;{@code <=0} 关闭</li>
 * </ul>
 *
 * <p><b>上限保险丝(批次 5 B1)</b>:idle/stdio 两档的返回值恒被钳进
 * {@code [0, MAX_WATCHDOG_MS]},超大值(含 {@code Long.MAX_VALUE})回退本档默认值 ——
 * 保证"空闲超时"在任何配置下都能触发,不会因配了个天文数字而让看门狗永不触发。
 * {@code 0} 仍是"禁用"开关,不受影响。钳制只发生在两个出口,不动 {@code IdleGuard}:
 * "看门狗依赖调用方 close 才退出"是 {@code IdleGuard} 明写的有意识取舍。
 *
 * <p><b>{@code 0} 的语义按档区分(批次 2 F2)</b>:idle/stdio 两档把 {@code 0} 当"禁用"开关
 * ({@code IdleGuard.wrap} 的 {@code <=0} 原样返回、{@code StdioTransport} 的
 * {@code timeout<=0} 走直读),解析层必须原样放行;connect/response 两档的下游是 JDK
 * {@code Duration},{@code Duration.ZERO} 会被 {@code HttpClient.Builder.connectTimeout} /
 * {@code HttpRequest.Builder.timeout} 拒收并在构造期抛 {@code IllegalArgumentException},
 * 故这两档的 {@code 0} 一律回退本档默认值 —— 这正是"非法值回退默认并告警,不因配错而崩"。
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

    /**
     * idle/stdio 两档看门狗超时的上限(毫秒,10 分钟);{@link #idleMillis()} /
     * {@link #stdioMillis()} 的返回值恒落在 {@code [0, MAX_WATCHDOG_MS]}。
     *
     * <p><b>为什么需要上限</b>:这两档的解析层把 {@code Long.parseLong} 的合法结果原样
     * 放行,{@code Long.MAX_VALUE} 会一路返回到 {@code IdleGuard.wrap} 的 {@code limitMillis},
     * 而看门狗判据是"已空闲毫秒 {@code >=} limitMillis" —— 一个几亿年才可能达到的阈值,
     * 等于把"流卡死时唯一能救场的保险丝"配成永不触发(批次 2 C 路实测:30 条不 close 的流
     * 在 {@code idle=MAX} 时 30/30 永久滞留、底层流 0 次关闭)。钳到有限值后,该判据在
     * 有限时间内必然成立。
     *
     * <p><b>为什么取 10 分钟</b>:与 {@link #DEFAULT_RESPONSE_MS}(等响应头 10 分钟)同量级,
     * 是项目已认可的最长等待口径;远大于两档默认的 2 分钟,正常及适度放大的配置零影响;
     * 而超过 10 分钟无任何数据,在任何 HTTP/SSE/stdio 场景都已属连接异常,再大只是拉长
     * 失效窗口、没有实际意义。两档语义对称(都是看门狗)、默认值相同,故共用一个上限,
     * 由 {@link #clampWatchdog(long, long)} 一处收口,不各写一份。
     */
    public static final long MAX_WATCHDOG_MS = 600_000L;

    /**
     * 取值会被直接交给 JDK {@code Duration} 的两档配置键。
     *
     * <p>为什么按键区分:四档共用 {@link #readEnvFrom(Map, String, long)} 解析,而 {@code 0}
     * 对 idle/stdio 是合法的"禁用"、对这两档是致命值,解析层必须分辨,不能一刀切。
     */
    private static final Set<String> DURATION_KEYS = Set.of(
            "JCC_API_CONNECT_TIMEOUT_MS", "JCC_API_RESPONSE_TIMEOUT_MS");

    private Timeouts() {
    }

    /**
     * 建连超时(毫秒);返回值恒 {@code > 0},{@code 0}/负数/非法值一律回退
     * {@link #DEFAULT_CONNECT_MS}。
     *
     * <p>为什么出口显式兜一次:8 个调用点一律写 {@code Duration.ofMillis(connectMillis())}
     * 再交给 {@code HttpClient.Builder.connectTimeout},{@code Duration.ZERO} 会在构造期抛
     * {@link IllegalArgumentException}。归一规则集中在 {@link #positiveOrDef(long, long)},
     * 解析层与出口共用一份判断,不放"同一个事实两张表"。
     */
    public static long connectMillis() {
        return positiveOrDef(readEnv("JCC_API_CONNECT_TIMEOUT_MS", DEFAULT_CONNECT_MS),
                DEFAULT_CONNECT_MS);
    }

    /**
     * 等响应头超时(毫秒);返回值恒 {@code > 0},同 {@link #connectMillis()} 的归一语义
     * (下游是 {@code HttpRequest.Builder.timeout},同样拒收 {@code Duration.ZERO})。
     */
    public static long responseMillis() {
        return positiveOrDef(readEnv("JCC_API_RESPONSE_TIMEOUT_MS", DEFAULT_RESPONSE_MS),
                DEFAULT_RESPONSE_MS);
    }

    /**
     * 交给 JDK {@code Duration} 的毫秒值必须 {@code > 0}:{@code <=0} 回退本档默认值。
     *
     * <p>为什么:{@code HttpClient.Builder.connectTimeout(Duration.ZERO)} 与
     * {@code HttpRequest.Builder.timeout(Duration.ZERO)} 都抛
     * {@code IllegalArgumentException: Invalid duration: PT0S}。类注释承诺"非法值回退默认
     * 并告警,不因配错而崩",而 {@code 0} 在 {@code Duration} 语境正是非法值。
     * 解析层({@link #readEnvFrom})与两个出口共用这一份规则,避免两处各写一份而漏改。
     */
    private static long positiveOrDef(long v, long def) {
        return v <= 0 ? def : v;
    }

    /**
     * 看门狗超时出口的统一钳制:把解析结果收进 {@code [0, MAX_WATCHDOG_MS]}。
     *
     * <p>为什么放在两个出口共用一处:idle/stdio 各有"系统属性 + 环境变量"两条解析路径、
     * 共四个返回点,各自判断上限极易漏改;收口成一个方法,四个返回点都过一遍。
     *
     * <p><b>0 必须原样放行</b>:它是"禁用"开关({@code IdleGuard.wrap} 的 {@code <=0} 原样
     * 返回、{@code StdioTransport} 的 {@code timeout<=0} 走直读),上限保险丝不能把开关抹掉。
     * 超大值(含 {@code Long.MAX_VALUE})一律<b>回退本档默认值</b>而非钳到上限:这是异常配置,
     * 回到已知安全的默认值比停在一个仍很大的边界更符合"保险丝"语义,且默认值必在上限内。
     */
    private static long clampWatchdog(long v, long def) {
        if (v == 0) {
            return 0;
        }
        // 解析层已把负数/非法回退到默认;这里再兜一次,保证返回值恒落在 [0, 上限]。
        if (v < 0 || v > MAX_WATCHDOG_MS) {
            return def;
        }
        return v;
    }

    /**
     * SSE 流内空闲超时(毫秒);系统属性 {@code jcc.api.idle.timeout.ms} 优先于环境变量。
     *
     * <p>返回值经 {@link #clampWatchdog(long, long)} 收进 {@code [0, MAX_WATCHDOG_MS]}:
     * {@code 0} 为禁用开关,超大值回退 {@link #DEFAULT_IDLE_MS},保证看门狗在任何配置下都能触发。
     */
    public static long idleMillis() {
        // 与 stdioMillis 同款接缝:系统属性优先。JVM 内改不了环境变量,而"服务端发完
        // 响应头再停住"这条路径必须能测 —— 没有接缝就只能真等 120 秒。
        // 用者已不止 LLM 的 SSE:WebFetch / WebSearch 也接了看门狗(见各自源码)。
        String prop = System.getProperty("jcc.api.idle.timeout.ms");
        if (prop != null && !prop.isBlank()) {
            try {
                long v = Long.parseLong(prop.strip());
                if (v >= 0) {
                    return clampWatchdog(v, DEFAULT_IDLE_MS);
                }
            } catch (NumberFormatException ignored) {
                // 拼错就回退环境变量/默认值,与既有 env 解析口径一致
            }
        }
        return clampWatchdog(readEnv("JCC_API_IDLE_TIMEOUT_MS", DEFAULT_IDLE_MS), DEFAULT_IDLE_MS);
    }

    /**
     * MCP stdio 读超时。
     *
     * <p>系统属性 {@code jcc.mcp.stdio.timeout.ms} 优先于环境变量(与
     * {@code -Djcc.trust.file} 同款接缝):JVM 内无法改环境变量,而"读超时后通道失效"
     * 这条路径必须能测 —— 那正是审查 §2.9 修的缺陷,没有接缝就只能靠等 120 秒。
     *
     * <p>与 {@link #idleMillis()} 同受 {@link #clampWatchdog(long, long)} 上限保险丝约束:
     * 超大值回退 {@link #DEFAULT_STDIO_MS},保证读超时在任何配置下都能触发。
     *
     * @return 超时毫秒数;{@code 0} 表示不设超时(禁用,阻塞到有输出为止),
     *         正数恒不超过 {@link #MAX_WATCHDOG_MS}
     */
    public static long stdioMillis() {
        String prop = System.getProperty("jcc.mcp.stdio.timeout.ms");
        if (prop != null && !prop.isBlank()) {
            try {
                long v = Long.parseLong(prop.strip());
                if (v >= 0) {
                    return clampWatchdog(v, DEFAULT_STDIO_MS);
                }
            } catch (NumberFormatException ignored) {
                // 拼错就回退环境变量/默认值,与既有 env 解析口径一致
            }
        }
        return clampWatchdog(readEnv("JCC_MCP_STDIO_TIMEOUT_MS", DEFAULT_STDIO_MS), DEFAULT_STDIO_MS);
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
            // 为什么按键分:0 对 idle/stdio 是"禁用"开关,必须原样放行;对 connect/response
            // 是把 Duration.ZERO 交给 JDK 的致命值,归一回默认。在这里统一拦,8+4 个调用点
            // 不必各自判断(逐个改易漏),"注入环境变量表"的测试接缝也覆盖得到这条契约。
            if (DURATION_KEYS.contains(key)) {
                return positiveOrDef(v, def);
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
