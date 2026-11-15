package dev.jclaudecode.net;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.http.HttpResponse;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * 有上限的 HTTP 响应体 {@link HttpResponse.BodyHandler}(OPEN-ITEMS §2.1 的
 * **rawPost 单点限流**)。
 *
 * <p><b>口径说明</b>:§2.1 立项要求「先统一可复用抽象，再一次性收编」。本类目前只完成
 * 前者 + {@code HttpTransport.rawPost}/{@code terminateSession} 两处换装；项目里另有
 * 4 处 {@code private static} 有界读取(语义是静默截断)与 {@code split} 二次复制**未收编**，
 * 详见批次 7 报告附录 B 发现 3。因此这里只称「读取阶段限流」，**不称根治**。
 *
 * <p><b>为什么要这个抽象</b>:{@code HttpResponse.BodyHandlers.ofString(...)} 会把响应体
 * <b>无上限全量读进堆</b>,失控或恶意的 MCP server 只要返回一个超大响应就能把 JVM 打爆;
 * 其后 {@code sseBody.split(..., -1)} 还会把整份字符串再复制成一个等大数组,而
 * {@code truncate()} 只作用于报错消息,救不了读取阶段。本类把"有界读取"收成
 * <b>单一公共出口</b>,而不是在每个调用点再写一份 {@code private static readLimited}
 * (项目里已有 4 处这样的平行实现),避免同一个事实散成五张表。
 *
 * <h3>为什么用 {@code BodySubscribers.mapping(ofInputStream(), ...)}</h3>
 * <ul>
 *   <li>JDK 21.0.2 <b>没有</b> {@code HttpResponse.BodyHandlers.limiting(...)}
 *       ({@code javap} 核实),不能靠现成 API 封顶。</li>
 *   <li>{@code ofInputStream()} 的下游<b>不会</b>把全量响应缓冲进堆:实测慢速 8MiB
 *       chunked 响应,mapper 只读到 4097 字节就抛,服务端仅写出 32KB 即被关流。
 *       因此"读一点、判一次"就能真正停止读取,不必自定义 {@link java.util.concurrent.Flow.Subscriber}。</li>
 *   <li>mapper 抛异常时,{@link java.net.http.HttpClient#send} 会解包并抛一个<b>顶层
 *       {@link IOException}</b>(JDK 21.0.2 实测)。这正好落在 {@code rawPost} 声明的
 *       {@code throws IOException} 上,调用方无需新增 catch,三个响应契约签名一字不改。</li>
 * </ul>
 *
 * <h3>为什么"超限即抛"而不是静默截断(§3.1 保守默认)</h3>
 * 静默截断会把一份残缺的 JSON/SSE 交给上层,失败点后移到 JSON-RPC 解析,报错变成
 * "第 N 个字符处意外结束"这类难懂的信息,反而比"响应体超过上限: 已读取=... 上限=..."
 * 更难排障。故本批采用<b>超限即抛 {@link IOException}</b>(其 cause 链里带
 * {@link ResponseBodyTooLargeException} 作为可判定标记),齐工后续若改判"截断并提示"
 * 或"落盘给路径",只需改 {@link #readBounded} 这一处,接口形态不受影响。
 *
 * <h3>类型不变</h3>
 * 正常路径下 mapper 返回完整 {@link String},{@code send(...)} 仍是
 * {@code HttpResponse<String>};超限时不返回 {@code HttpResponse} 而是抛异常。
 * 因此 {@code HttpTransport.rawPost} 只需替换 BodyHandler 实参,
 * {@code probeAndSend / handleResponse / doLegacyPost} 三个契约的签名与逻辑完全不动。
 *
 * <h3>上限与接缝</h3>
 * 默认 {@value #DEFAULT_MAX_BYTES} 字节(4 MiB):与 {@code WebFetchTool.MAX_BODY_BYTES}
 * (2 MiB)/ {@code WebSearchTool}(4 MiB)同量级;JSON-RPC / SSE 单条响应通常只有几 KB,
 * 4 MiB 对正常响应零影响,却能挡住量级失控的响应。接缝是系统属性
 * {@value #MAX_BYTES_PROPERTY}(为什么只有系统属性、不另引环境变量,见该常量 Javadoc):
 * 非法 / 非正值回退默认并告警(与 {@link Timeouts} 同款口径)。上限<b>每次调用都重新读取</b>,
 * 便于测试在 JVM 内注入小上限,而不依赖类加载顺序。
 */
public final class BoundedBodyHandlers {

    /** 默认响应体上限 4 MiB(取值理由见类注释)。 */
    public static final long DEFAULT_MAX_BYTES = 4L * 1024 * 1024;

    /**
     * 上限的系统属性接缝名(测试用它在 JVM 内注入小上限)。
     *
     * <p><b>为什么只有系统属性、没有环境变量</b>:JVM 内改不了 {@code System.getenv()},
     * 测试能注入的只有系统属性;而新增一个 {@code JCC_*} 环境变量会被第 5 批立的
     * {@code EnvVarDocDisciplineTest} 逮到 —— 它要求 src/main 实读的每个 JCC_* 键都登记进
     * {@code docs/notes/41-env清单.md} 的「当前权威清单」,双向一致,多一个即红。本批文件
     * 所有权禁改 docs/,故刻意不引入新环境变量键:既不制造"源码有、清单无"的红,也不给
     * 未来留文档漂移。若将来确要支持环境变量,须先由文档负责人把键登记进权威清单再加读取分支。
     */
    public static final String MAX_BYTES_PROPERTY = "jcc.http.max.response.bytes";

    private BoundedBodyHandlers() {
    }

    /**
     * 当前生效的响应体上限(字节)。系统属性非法 / 非正 / 缺失时回退
     * {@link #DEFAULT_MAX_BYTES} 并告警,绝不因配置拼错而崩(与 {@link Timeouts} 一致)。
     *
     * <p><b>为什么每次调用都读</b>:{@code System.setProperty} 是 JVM 内唯一可控的注入点,
     * 若把结果缓存进 {@code static final},测试在类已加载后再设属性就不生效,顺序一乱即假绿。
     */
    public static long maxBytes() {
        String prop = System.getProperty(MAX_BYTES_PROPERTY);
        if (prop != null && !prop.isBlank()) {
            Long v = parsePositiveOrNull(prop);
            if (v != null) {
                return v;
            }
            System.err.println("[警告] 系统属性 " + MAX_BYTES_PROPERTY
                    + " 不是合法正字节数,回退默认 " + DEFAULT_MAX_BYTES + ": " + prop);
        }
        return DEFAULT_MAX_BYTES;
    }

    private static Long parsePositiveOrNull(String raw) {
        try {
            long v = Long.parseLong(raw.strip());
            return v > 0 ? v : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 用当前生效上限、UTF-8 返回一个有上限的 {@code BodyHandler<String>}。
     *
     * <p>这是给 {@code HttpTransport.rawPost} 用的默认出口:替换
     * {@code BodyHandlers.ofString(StandardCharsets.UTF_8)} 即可,{@code HttpResponse<String>}
     * 类型不变。UTF-8 与原实现逐字一致(原 {@code ofString} 也是固定 UTF-8,不看
     * Content-Type 的 charset)。
     */
    public static HttpResponse.BodyHandler<String> ofString() {
        return ofString(maxBytes(), StandardCharsets.UTF_8);
    }

    /** 显式指定上限、UTF-8(供复用与测试)。 */
    public static HttpResponse.BodyHandler<String> ofString(long maxBytes) {
        return ofString(maxBytes, StandardCharsets.UTF_8);
    }

    /**
     * 完整出口:显式上限 + 字符集。
     *
     * @param maxBytes 最多读取的字节数,必须 {@code > 0}
     * @param charset  解码字符集
     * @return 正常路径产出完整字符串的 BodyHandler;超限时由 {@code send} 抛 IOException
     * @throws IllegalArgumentException maxBytes {@code <= 0}
     * @throws NullPointerException     charset 为 {@code null}
     */
    public static HttpResponse.BodyHandler<String> ofString(long maxBytes, Charset charset) {
        if (maxBytes <= 0) {
            throw new IllegalArgumentException("maxBytes 必须 > 0,实际 " + maxBytes);
        }
        Objects.requireNonNull(charset, "charset");
        // mapping 里 mapper 抛的异常会被 HttpClient.send 解包成顶层 IOException(见类注释),
        // 故这里用 UncheckedIOException 承载 checked 的超限异常,是刻意的桥接,不是吞异常。
        return info -> HttpResponse.BodySubscribers.mapping(
                HttpResponse.BodySubscribers.ofInputStream(),
                in -> readBounded(in, maxBytes, charset));
    }

    /**
     * 有界读取一个 {@link InputStream} 到 {@link String}:<b>最多读 {@code maxBytes + 1}
     * 字节</b>,一旦读满第 {@code maxBytes + 1} 个字节即判定超限、停止读取并抛异常;
     * 流在 {@code maxBytes} 字节内 EOF 则返回完整文本。
     *
     * <p><b>为什么是 {@code max + 1} 而不是 {@code max}</b>:只请求 {@code max} 字节时,
     * "恰好读满 max"与"还有更多数据"无法区分 —— 前者是合法响应,后者已超限。多读
     * 一个字节就能精确判定:{@code readNBytes(max+1)} 返回长度 == max+1 说明流里还有
     * 数据(超限);返回长度 <= max 说明已到 EOF(合法)。这一个字节同时也是"已读取"
     * 的确定值,让报错与测试都能给出精确数字,而不必赌 GC 去采样内存峰值。
     *
     * <p><b>停止读取</b>:{@code try(in)} 在 mapper 退出时关闭 {@code ofInputStream()} 的
     * 流,JDK 随即取消订阅并关连接,服务端后续字节不再进入堆(实测见类注释)。
     *
     * <p><b>边界:只封体积,不封时间</b>。限流保证"不会有超过上限的字节进入堆",
     * 但不保证"有界时间内返回":若服务端声明的 Content-Length 与实际发送量不一致、
     * 或挂住不发字节,{@code readNBytes} 仍会阻塞 —— {@code HttpRequest.timeout()}
     * 在收到响应头后不再保护 body 阶段。时间维度由调用方的 {@code IdleGuard}
     * 或请求级超时负责,不要把本类当成"有界返回"的保证(批次 7 附录 B 发现 5)。
     *
     * <p>package-private:是抽象的核心逻辑,开放给同包测试注入计数 InputStream 做确定性
     * 校验;不扩大 public API 面。<b>未来若要统一项目里 4 处 {@code private static}
     * 有界读取</b>,可把它提升为 public —— 但须注意它们是"静默截断"语义,与本方法
     * "超限即抛"不同,统一前必须先对齐 §3.1 决策,不能直接替换。
     *
     * @param in       响应流(方法内负责关闭)
     * @param maxBytes 上限字节数,{@code > 0}
     * @param charset  解码字符集
     * @return 完整响应文本(长度按字节计 {@code <= maxBytes})
     * @throws UncheckedIOException 超限时 cause 为 {@link ResponseBodyTooLargeException};
     *                              底层读取失败时 cause 为原始 {@link IOException}
     */
    static String readBounded(InputStream in, long maxBytes, Charset charset) {
        // 钳位必须在 long 域完成、再加 1:若写成 Math.min(maxBytes + 1L, Integer.MAX_VALUE),
        // maxBytes = Long.MAX_VALUE 时 +1L 溢出成 Long.MIN_VALUE,钳位后 (int) 得 0,
        // readNBytes(0) 会把任何正常响应静默读成空串(批次 7 附录 B 发现 1,P1)。
        long effective = Math.min(maxBytes, Integer.MAX_VALUE - 1L);
        int cap = (int) (effective + 1L);
        try (in) {
            byte[] bytes = in.readNBytes(cap);
            if (bytes.length > maxBytes) {
                // 超过上限:不再多读一个字节,直接抛可判定标记(消息含已读字节数与上限)。
                throw new UncheckedIOException(
                        new ResponseBodyTooLargeException(bytes.length, maxBytes));
            }
            return new String(bytes, charset);
        } catch (IOException e) {
            // 读取/关闭流本身失败:包成 UncheckedIOException 交给 send 解包成 IOException。
            // 注意 UncheckedIOException 不是 IOException 的子类,上面的超限异常不会被这里吞掉。
            throw new UncheckedIOException(e);
        }
    }
}
