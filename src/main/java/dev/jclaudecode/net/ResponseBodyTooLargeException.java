package dev.jclaudecode.net;

import java.io.IOException;

/**
 * HTTP 响应体超过 {@link BoundedBodyHandlers} 的上限时抛出的<b>可判定标记</b>异常。
 *
 * <p><b>为什么单独建类而不只用普通 IOException + 消息匹配</b>:消息是给人看的,不适合做
 * 分支判据;单独的类型让上层(以及未来把"超限"翻译成可操作提示的代码)能可靠地区分
 * "响应体太大"与"网络断了 / 会话过期 / 状态码不对"这些真正不同的故障,并能通过
 * {@link #bytesRead()} / {@link #maxBytes()} 读到结构化的数字,而不必去解析文本。
 *
 * <p><b>为什么消息里要带字节数与上限</b>:本异常在 {@code BodySubscribers.mapping} 的
 * mapper 里抛出,JDK {@link java.net.http.HttpClient#send} 会把它包成一个顶层
 * {@link IOException}(实测 JDK 21.0.2:mapper 抛 {@code UncheckedIOException} 时,
 * {@code send} 解包后抛 {@code new IOException(cause)}),最终到达调用方的就是一条
 * {@code IOException}。把"已读取多少 / 上限多少"写进消息,能保证即便调用方不做类型判定,
 * 终端里看到的仍是可读、可排障的报错,而不是一句含糊的"读取失败"。
 *
 * <p><b>serialVersionUID</b>:阿里巴巴 Java 开发手册要求异常类显式定义,避免跨版本
 * 序列化时因隐式 UID 变化导致反序列化失败(与 {@code HttpTransport.SessionExpiredException}
 * 同款纪律)。
 */
public class ResponseBodyTooLargeException extends IOException {

    /** 序列化版本号(异常类显式定义,见类注释)。 */
    private static final long serialVersionUID = 1L;

    private final long bytesRead;
    private final long maxBytes;

    /**
     * @param bytesRead 触顶时实际已读取的字节数(有界读取停止前读到的量,恒 = maxBytes + 1)
     * @param maxBytes  本次生效的上限
     */
    public ResponseBodyTooLargeException(long bytesRead, long maxBytes) {
        super(buildMessage(bytesRead, maxBytes));
        this.bytesRead = bytesRead;
        this.maxBytes = maxBytes;
    }

    private static String buildMessage(long bytesRead, long maxBytes) {
        // 格式被 HttpTransportBoundedResponseTest 的正则解析,用于确定性断言"读取有界"。
        // 改动此文案时须同步改测试,别让断言退化成零命中式假绿。
        return "HTTP 响应体超过上限: 已读取=" + bytesRead + " 字节, 上限=" + maxBytes
                + " 字节 (可用系统属性 " + BoundedBodyHandlers.MAX_BYTES_PROPERTY + " 调整)";
    }

    /** 触顶时实际已读取的字节数。 */
    public long bytesRead() {
        return bytesRead;
    }

    /** 本次生效的上限字节数。 */
    public long maxBytes() {
        return maxBytes;
    }
}
