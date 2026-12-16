package dev.jclaudecode.net;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * 有上限的 HTTP 响应体 {@link HttpResponse.BodyHandler}(OPEN-ITEMS §2.1 的
 * **超限即抛**出口)。
 *
 * <p><b>口径说明(第 8 批更新)</b>:第 7 批只完成了「rawPost / terminateSession 两处换装」，
 * 当时项目里另有 5 处 {@code private static} 有界读取未收编、{@code split} 二次复制仍在，
 * 故只称「读取阶段限流」。<b>第 8 批已把字节级读取统一到 {@link BoundedReads}</b>：
 * 本类只负责"超限时抛 {@link IOException}"这一种语义，另外 5 处调用点各自保留
 * 「静默截断 / 截断加提示 / 413 / 诊断文本」的语义但不再自己读字节；
 * {@code sseBody.split(..., -1)} 也改为逐行迭代，消除等大数组复制。
 * 防复发由 {@code BoundedReadsDisciplineTest} 零豁免源码扫描负责。
 *
 * <p><b>为什么要这个抽象</b>:{@code HttpResponse.BodyHandlers.ofString(...)} 会把响应体
 * <b>无上限全量读进堆</b>,失控或恶意的 MCP server 只要返回一个超大响应就能把 JVM 打爆;
 * {@code truncate()} 只作用于报错消息,救不了读取阶段。本类把"HTTP 响应体的有界读取"
 * 收成<b>单一公共出口</b>,字节级原语则统一复用 {@link BoundedReads},
 * 避免同一个事实散成六张表(第 7 批附录 B 发现 3)。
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
 * <h3>类型不变（只对 {@link #ofString()} 出口成立）</h3>
 * 正常路径下 mapper 返回完整 {@link String},{@code send(...)} 仍是
 * {@code HttpResponse<String>};超限时不返回 {@code HttpResponse} 而是抛异常。
 * 因此 {@code http.send(req, BoundedBodyHandlers.ofString())} 形态的调用点只替换了
 * BodyHandler 实参,方法签名与上层逻辑不动。
 *
 * <p><b>2026-11-27 起的第二个出口（批次 9 校准）</b>:{@code HttpTransport.rawPost} 为给
 * 响应体读取加空闲看门狗,改用 {@code BodyHandlers.ofInputStream()} 先拿响应头,再在调用
 * 线程调 {@link #readStringWithIdleTimeout(InputStream, long)} 读流,返回私有记录
 * {@code PostResponse(statusCode, headers, body)}—— 它<b>不再</b>经 {@code ofString()}
 * 出口,{@code probeAndSend / handleResponse / doLegacyPost} 的入参也随之改为该记录。
 * 两个出口共用同一字节级原语({@link #readBounded} → {@link BoundedReads#readAtMost}),
 * 字节上限与「超限即抛」语义完全一致,只是读取时机与超时保护不同。
 *
 * <p><b>第 13 批（2026-12-16，§2.22）</b>:剩余的 {@code http.send(req, ofString())} 调用点
 * （ModelDiscovery / OAuthFlow×2）也被发现缺时间界 —— {@code HttpRequest.timeout()} 只保护到
 * 响应头。现统一改走 {@link #sendAndRead(HttpClient, HttpRequest, long)}（内部即
 * {@code ofInputStream()} + {@link #readStringWithIdleTimeout}）；{@code HttpTransport.close()}
 * 的 DELETE 改为 {@code ofInputStream()} 后立即关流。生产代码自本批起<b>零调用</b>
 * {@link #ofString()}，由 {@code BoundedReadsDisciplineTest} 新增的零豁免规则守住；
 * {@code ofString()} 作为公开工具保留给测试/外部调用方。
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
     * <p><b>保留的 BodyHandler 形态出口（生产代码自第 13 批起零调用）</b>：
 * {@code http.send(req, BodyHandler<String>)} 形态把响应体读取封在 {@code send} 内，只有
 * 字节上限、没有时间界（响应头到达后 {@code timeout} 不再保护 body）。ModelDiscovery /
 * OAuthFlow 已改走 {@link #sendAndRead}，{@code HttpTransport.close()} 的 DELETE 改为
 * {@code ofInputStream()} + 立即关流，生产代码不得再新增本方法的调用
 * （{@code BoundedReadsDisciplineTest} 零豁免扫描）。本方法保留为公开工具供测试与外部调用方。
 * 替换 {@code BodyHandlers.ofString(StandardCharsets.UTF_8)} 即可,{@code HttpResponse<String>}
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
     * 读取有界、带空闲看门狗的 UTF-8 响应体（供 {@code HttpTransport.rawPost} 等先取响应头、
     * 再在调用线程读流的调用点使用）。
     *
     * <p>与 {@link #ofString()} 共用同一字节级原语 {@link BoundedReads#readAtMost}
     * （经 {@link #readBounded}）：<b>超限即抛</b>，异常本身就是
     * {@link ResponseBodyTooLargeException}（不经过 {@code HttpClient} 的异常解包层），
     * 超限提前退出时同样关流。响应体读取阶段受 {@link IdleGuard} 保护：服务端发完响应头后
     * 停住不再发字节时，看门狗从外部关流，阻塞中的读被唤醒后由本方法报 <b>空闲超时</b>
     * （而不是笼统的流关闭）。
     *
     * <p><b>流的生命周期</b>：本方法负责关闭 {@code in} —— 正常读完、超限、空闲超时、读取失败
     * 四条出口都经 {@link #readBounded} 的 {@code try (in)} 关流。
     * {@code idleMillis <= 0} 表示关闭看门狗（与 {@link IdleGuard#wrap} 同口径），
     * 此时不做空闲检测，只保留字节上限。
     *
     * @param in         响应体输入流（由本方法负责关闭，不得为 {@code null}）
     * @param idleMillis 最长允许的无数据毫秒数；{@code <= 0} 关闭看门狗
     * @return 完整响应体文本（UTF-8，字节数不超过 {@link #maxBytes()}）
     * @throws IOException 响应体超限时抛出 {@link ResponseBodyTooLargeException}（带已读/上限）；
     *                     空闲超时或底层读取失败时抛出 {@code IOException}
     */
    public static String readStringWithIdleTimeout(InputStream in, long idleMillis) throws IOException {
        InputStream guarded = IdleGuard.wrap(in, idleMillis);
        String text;
        try {
            text = readBounded(guarded, maxBytes(), StandardCharsets.UTF_8);
        } catch (UncheckedIOException failure) {
            if (IdleGuard.wasIdleClosed(guarded)) {
                throw new IOException("HTTP 响应体空闲超时（" + idleMillis + "ms）", failure.getCause());
            }
            throw failure.getCause();
        }
        if (IdleGuard.wasIdleClosed(guarded)) {
            throw new IOException("HTTP 响应体空闲超时（" + idleMillis + "ms）");
        }
        return text;
    }

    /**
     * 轻量「发送 + 有界读取响应体」出口（第 13 批，OPEN-ITEMS §2.22）：先用
     * {@code BodyHandlers.ofInputStream()} 拿响应头，再在调用线程用
     * {@link #readStringWithIdleTimeout(InputStream, long)} 按 4MiB 字节上限 + 空闲看门狗
     * 读出 UTF-8 响应体，返回 {@link BoundedResponse} 快照（状态码 + 响应头 + 响应体文本）。
     *
     * <p><b>为什么需要它</b>：{@link #ofString()} 形态的 {@code http.send(req, BodyHandler)}
     * 把响应体读取封在 {@code send} 内部，最多只受 {@code HttpRequest.timeout}（只保护到响应头）
     * 与字节上限约束 —— 对端发完响应头后停住不发完 body 时会无限阻塞（第 12 批 §2.21 同族缺陷）。
     * 本出口把「等响应头」与「读 body」拆开：前者仍由请求超时保护，后者由空闲看门狗保护。
     *
     * @param http       使用的 HttpClient
     * @param request    已完成构建的请求（其 {@code timeout} 照旧只保护到响应头）
     * @param idleMillis 响应体最长允许的无数据毫秒数；{@code <= 0} 关闭空闲看门狗（只保留字节上限）
     * @return 状态码 + 响应头 + 完整响应体文本（UTF-8）
     * @throws IOException          网络错误、请求超时、响应体超限（{@link ResponseBodyTooLargeException}）、
     *                              响应体空闲超时或底层读取失败
     * @throws InterruptedException 发送/等待被中断
     */
    public static BoundedResponse sendAndRead(HttpClient http, HttpRequest request, long idleMillis)
            throws IOException, InterruptedException {
        HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        String body = readStringWithIdleTimeout(response.body(), idleMillis);
        return new BoundedResponse(response.statusCode(), response.headers(), body);
    }

    /**
     * {@link #sendAndRead} 的响应快照：状态码 + 响应头 + 已读取的响应体文本。
     *
     * @param statusCode HTTP 状态码
     * @param headers    响应头（JDK 只读视图）
     * @param body       已按字节上限 + 空闲看门狗读取的响应体文本（UTF-8）
     */
    public record BoundedResponse(int statusCode, HttpHeaders headers, String body) {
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
     * <p><b>第 8 批:字节级读取已委托 {@link BoundedReads#readAtMost}</b>,本方法只保留
     * "超限即抛"这一种语义。package-private:开放给同包测试注入计数 InputStream 做确定性
     * 校验,不扩大 public API 面。{@code max + 1} 探测与 long 域钳位的唯一实现在
     * {@code BoundedReads},改动请去那里,不要在本类再复制一份循环。
     *
     * @param in       响应流(方法内负责关闭)
     * @param maxBytes 上限字节数,{@code > 0}
     * @param charset  解码字符集
     * @return 完整响应文本(长度按字节计 {@code <= maxBytes})
     * @throws UncheckedIOException 超限时 cause 为 {@link ResponseBodyTooLargeException};
     *                              底层读取失败时 cause 为原始 {@link IOException}
     */
    static String readBounded(InputStream in, long maxBytes, Charset charset) {
        try (in) {
            BoundedReads.CappedBytes result = BoundedReads.readAtMost(in, maxBytes);
            if (result.capped()) {
                // result.bytes().length == maxBytes + 1,即"已读取"的确定值。
                // 超过上限:不再多读一个字节,直接抛可判定标记(消息含已读字节数与上限)。
                throw new UncheckedIOException(
                        new ResponseBodyTooLargeException(result.bytes().length, maxBytes));
            }
            return result.text(charset);
        } catch (IOException e) {
            // 读取/关闭流本身失败:包成 UncheckedIOException 交给 send 解包成 IOException。
            // 注意 UncheckedIOException 不是 IOException 的子类,上面的超限异常不会被这里吞掉。
            throw new UncheckedIOException(e);
        }
    }
}
