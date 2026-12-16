package dev.jclaudecode.net;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.Arrays;

/**
 * 有界读取的<b>单一字节级原语</b>（分期分批 Code Review 第 8 批，OPEN-ITEMS §2.1 真收口）。
 *
 * <p><b>为什么要有这个类</b>：第 7 批附录 B 发现 3 指出，项目里同时存在 6 份"限量读流"
 * 的平行实现 —— {@code AnthropicProvider.readLimited}、
 * {@code OpenAICompatProvider.readLimited}（两份逐字相同）、
 * {@code WebFetchTool.readLimitedText}、{@code WebSearchTool.readCapped}、
 * {@code HeadlessHttpServer.readBounded}，以及第 7 批新增的
 * {@code BoundedBodyHandlers.readBounded}。同一件事散成六张表，结果就是
 * ① 溢出钳位只修了其中一处（附录 B 发现 1 的 {@code Long.MAX_VALUE} 静默吞响应）；
 * ② "超限"到底该抛、该截断、还是该回 413，各写各的、无法统一评审；
 * ③ 新代码很容易再复制出第 7 份。本类把<b>字节读取与超限判定</b>收成唯一出口，
 * 各调用点只保留自己的<b>语义</b>（抛 / 截断 / 413 / 诊断文本）。
 *
 * <h3>统一契约</h3>
 * <ul>
 *   <li><b>最多读 {@code maxBytes + 1} 字节</b>：多读一个字节才能区分"恰好等于上限"
 *       （合法）与"后面还有数据"（超限）。因此超限判据是
 *       {@code bytes.length > maxBytes}，而不是等到下一次 {@code read} 返回非 -1。</li>
 *   <li><b>钳位在 long 域完成再 {@code +1}</b>：若写成
 *       {@code Math.min(maxBytes + 1L, Integer.MAX_VALUE)}，
 *       {@code maxBytes = Long.MAX_VALUE} 会先溢出成 {@code Long.MIN_VALUE}，
 *       {@code (int)} 得 0，{@code readNBytes(0)} 把任何正常响应静默读成空串
 *       （第 7 批附录 B 发现 1，P1）。本类与 {@link BoundedBodyHandlers} 共用这一条规则。</li>
 *   <li><b>不关闭流</b>：流的生命周期属于调用方。需要"读完即关"的用
 *       {@link #readStringAndClose}；{@link BoundedBodyHandlers#ofString} 与
 *       {@link BoundedReads#readDiagnostic} 则刻意不关（前者由 mapper 的
 *       {@code try (in)} 关，后者要与 provider 的错误流共享关闭时机）。</li>
 *   <li><b>只封体积，不封时间</b>：{@code readNBytes} 在畸形 Content-Length
 *       或服务端挂起时仍会阻塞；时间维度由 {@link IdleGuard} / 请求级超时负责
 *       （第 7 批附录 B 发现 5）。</li>
 * </ul>
 *
 * <h3>语义分层（不要跨层替换）</h3>
 * <table border="1">
 *   <caption>各调用点的语义由调用点自己决定，本类只提供字节与判定</caption>
 *   <tr><th>调用点</th><th>超限时</th><th>出口</th></tr>
 *   <tr><td>{@code HttpTransport.rawPost}（{@link BoundedBodyHandlers#readStringWithIdleTimeout}）/
 *       {@code ModelDiscovery}、{@code OAuthFlow}（{@link BoundedBodyHandlers#sendAndRead}，内部同走
 *       {@code readStringWithIdleTimeout}）；{@link BoundedBodyHandlers#ofString} 为保留出口（生产零调用）</td>
 *       <td>抛可判定异常</td><td>{@link #readAtMost}</td></tr>
     *   <tr><td>{@code WebFetchTool}</td><td>静默截断（只承诺前 N 字节）</td>
     *       <td>{@link #readStringAndClose} → {@link #readPrefix}</td></tr>
 *   <tr><td>{@code WebSearchTool}</td><td>截断并附 HTML 注释提示</td>
 *       <td>{@link #readAtMost}</td></tr>
 *   <tr><td>{@code HeadlessHttpServer}</td><td>返回 null → HTTP 413</td>
 *       <td>{@link #readAtMost}</td></tr>
     *   <tr><td>{@code AnthropicProvider / OpenAICompatProvider}</td>
     *       <td>静默截断；读取失败转诊断文本，绝不抛</td>
     *       <td>{@link #readDiagnostic} → {@link #readPrefix}</td></tr>
 * </table>
 *
 * <p><b>纪律</b>：{@code BoundedReadsDisciplineTest} 零豁免扫描全仓，禁止再出现
 * 第二处 {@code readNBytes(} 或第二份 {@code private static readLimited/readCapped/readBounded}。
 * 新增有界读取需求时请扩展本类，不要就地复制循环。
 */
public final class BoundedReads {

    private BoundedReads() {
    }

    /**
     * 一次有界读取的结果。
     *
     * @param bytes    实际读到的字节，长度最多 {@code maxBytes + 1}（可能含那 1 个探测字节）。
     *                <b>这是内部数组，不要修改</b>：为避免 4MiB 级响应再复制一份，
     *                accessor 刻意直接返回；需要独立副本请用 {@link #payload()}。
     * @param capped   是否超限（{@code bytes.length > maxBytes}）
     * @param maxBytes 本次上限
     */
    public record CappedBytes(byte[] bytes, boolean capped, long maxBytes) {

        /**
         * 有效负载长度：未超限时是全部字节；超限时去掉最后那个仅用于判定的探测字节。
         *
         * <p>只有 {@code capped == true} 时 {@code maxBytes < bytes.length <= Integer.MAX_VALUE}，
         * 因此这里转 {@code int} 不会溢出。
         */
        public int payloadLength() {
            return capped ? (int) maxBytes : bytes.length;
        }

        /** 按有效负载长度解码，不复制数组。 */
        public String text(Charset charset) {
            return new String(bytes, 0, payloadLength(), charset);
        }

        /** 有效负载副本；未超限时直接复用原数组（避免一次大数组复制）。 */
        public byte[] payload() {
            return capped ? Arrays.copyOf(bytes, payloadLength()) : bytes;
        }
    }

    /**
     * 最多读 {@code maxBytes + 1} 字节并判定是否超限；<b>不关闭</b> {@code in}。
     *
     * <p>恰好等于上限时 {@code readNBytes(max+1)} 读完即 EOF，底层真实读取量就是
     * {@code maxBytes}，不会多读（{@code BoundedBodyHandlersTest} 的
     * {@code exactLimitStreamIsReturnedByteForByte} 钉住这条）。
     *
     * @param in       输入流，由调用方负责关闭
     * @param maxBytes 上限字节数，必须 {@code > 0}
     * @return 读取结果；{@code capped()} 为 {@code true} 时 {@code bytes()} 含 1 个探测字节
     * @throws IOException           底层读取失败
     * @throws IllegalArgumentException {@code maxBytes <= 0}
     * @throws NullPointerException  {@code in} 为 {@code null}
     */
    public static CappedBytes readAtMost(InputStream in, long maxBytes) throws IOException {
        if (maxBytes <= 0) {
            throw new IllegalArgumentException("maxBytes 必须 > 0,实际 " + maxBytes);
        }
        java.util.Objects.requireNonNull(in, "in");
        // 必须在 long 域钳位、之后才 +1：否则 Long.MAX_VALUE 先溢出成负数，
        // (int) 得 0，readNBytes(0) 会把正常响应静默读成空串（批次 7 附录 B 发现 1）。
        long effective = Math.min(maxBytes, Integer.MAX_VALUE - 1L);
        int cap = (int) (effective + 1L);
        byte[] bytes = in.readNBytes(cap);
        return new CappedBytes(bytes, bytes.length > maxBytes, maxBytes);
    }

    /**
     * 只取前 {@code maxBytes} 字节，<b>不探测第 {@code maxBytes + 1} 字节、不判超限</b>
     * （「静默截断且不需要知道是否超限」的语义）。
     *
     * <p><b>为什么必须和 {@link #readAtMost} 分开</b>：诊断文本 / 网页抓取这类调用点
     * 只承诺「前 N 字节可用」，根本不关心后面还有没有数据。若让它们也走 {@code max+1}
     * 探测，当流恰好发满 N 字节却不主动 EOF（异常/恶意服务端用 chunked 发满上限后挂住）
     * 时，就会为那一个探测字节一直等到连接超时 —— 而 {@code HttpRequest.timeout()}
     * 在收到响应头后不再保护 body 阶段。旧实现分别是 {@code readNBytes(max)} 与
     * {@code readNBytes(min(max, MAX_INT))}，<b>读满即返回</b>；收编必须逐字保住这个性质。
     * 这是专家复核第 8 批时抓到的回归，由 {@code BoundedReadsPrefixTest} 钉住。
     *
     * <p>钳位到 {@code Integer.MAX_VALUE}（不需要给 +1 留空间），{@code Long.MAX_VALUE}
     * 这类"关闭限流"的超大上限下仍然只是读到 EOF，不会溢出成 0。
     *
     * @throws IOException           底层读取失败
     * @throws IllegalArgumentException {@code maxBytes <= 0}
     */
    public static String readPrefix(InputStream in, long maxBytes, Charset charset)
            throws IOException {
        if (maxBytes <= 0) {
            throw new IllegalArgumentException("maxBytes 必须 > 0,实际 " + maxBytes);
        }
        java.util.Objects.requireNonNull(in, "in");
        int cap = (int) Math.min(maxBytes, Integer.MAX_VALUE);
        return new String(in.readNBytes(cap), charset);
    }

    /**
     * 静默截断 + 读完关流（{@code WebFetchTool} 语义）。
     *
     * <p>为什么单独给一个关流出口：{@code WebFetchTool} 原来的
     * {@code readLimitedText} 用 {@code try (in)} 关流，而错误响应路径还要在
     * catch 里用 {@link IdleGuard#wasIdleClosed} 判断是不是看门狗关的；
     * 把"关流"留在本方法里，调用方的 catch 语义与原来逐字一致。
     *
     * <p>走 {@link #readPrefix} 而非 {@link #readAtMost}：只取前 N 字节，不多读探测字节。
     *
     * @throws IOException 底层读取或关闭失败
     */
    public static String readStringAndClose(InputStream in, long maxBytes, Charset charset)
            throws IOException {
        try (in) {
            return readPrefix(in, maxBytes, charset);
        }
    }

    /**
     * 诊断文本读取（两个 LLM provider 的错误响应体共用）：静默截断，
     * <b>读取失败也不抛新异常</b>，而是把失败原因拼进返回文本 —— 诊断信息优先于
     * 异常链完整性。刻意不关流，关闭时机由 provider 自己掌握（与旧
     * {@code readLimited} 逐字一致）。
     *
     * <p>走 {@link #readPrefix}：旧实现 {@code readNBytes(max)} 读满即返回，
     * 不得因"统一抽象"引入第 {@code max+1} 字节的等待（见该方法 Javadoc）。
     */
    public static String readDiagnostic(InputStream in, long maxBytes, Charset charset) {
        try {
            return readPrefix(in, maxBytes, charset);
        } catch (IOException e) {
            return "(读取响应体失败: " + e.getMessage() + ")";
        }
    }
}
