package dev.jclaudecode.llm;

import java.io.IOException;

/**
 * 流未正常结束异常(审查 §2.13,round 491)。
 *
 * <p><b>要解决的问题</b>:两家 provider 的读循环都是"读到 EOF 即结束",<b>不记录终止哨兵
 * 是否到达</b>(Anthropic 的 {@code message_stop} / OpenAI 兼容的 {@code [DONE]})。
 * 于是两种常见故障都表现为"静默的空答复":
 * <ul>
 *   <li>公司代理/Gateway 对 API 域名返回 {@code 200 + text/html} 登录页 —— 一行 {@code data:}
 *       都没有,读循环立刻 EOF,{@code blocks=[]}、{@code stopReason=null};</li>
 *   <li>SSE 写到一半连接断开 —— 同样拿不到终止哨兵。</li>
 * </ul>
 * 两者都会被 {@code AgentLoop} 当成"模型直接答复了(只是内容为空)"正常落盘并结束本轮,
 * 用户看到的是"什么都没发生",而真正的失败原因(网关拦截/网络中断)一个字都没露出来。
 *
 * <p><b>为什么单独立类而不复用 {@link SseStreamException}</b>:那个类的语义是
 * "HTTP 200 但<b>流里推了一个 error 帧</b>",它的判定依赖 {@code error.type} 到 HTTP 语义的
 * 映射(overloaded_error→529 …)。本类描述的是"<b>流根本没正常收尾</b>"——
 * 没有 error 帧、没有类型可映射,硬塞进那个类只能靠伪造一个假 type 来"骗过"可重试判定,
 * 一旦有人将来收紧类型映射就会悄悄退化成不重试。平级新建,由 {@link WithRetry} 并列认这三者。
 *
 * <p><b>为什么可重试</b>:截断与网关拦截都是<b>瞬时/环境性</b>故障,同一请求重发往往就好了
 * (代理登录页多发几次也一样失败,但代价只是三次退避,换来的是一个<b>明确的错误</b>而不是空答复)。
 */
public final class StreamIncompleteException extends IOException {

    private static final long serialVersionUID = 1L;

    /** 人类可读的具体原因(不含协议内部细节之外的敏感内容)。 */
    private final String detail;

    /**
     * @param detail 具体原因描述
     */
    public StreamIncompleteException(String detail) {
        super("流未正常结束: " + (detail == null ? "" : detail));
        this.detail = detail == null ? "" : detail;
    }

    /**
     * 具体原因(供日志与上层装配提示文本)。
     *
     * @return 原因描述
     */
    public String detail() {
        return detail;
    }
}
