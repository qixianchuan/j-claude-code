package dev.jclaudecode.model;

import java.util.Locale;

/**
 * 对话角色。Anthropic Messages API 仅支持 user / assistant 两种消息角色
 * (系统提示通过独立的 {@code system} 字段传递,不作为消息角色),
 * 因此本枚举也只有这两个取值。
 *
 * <p><b>各取值语义</b>:
 * <ul>
 *   <li>{@link #USER} —— 用户输入侧。注意它同时也承载"工具结果":
 *       Anthropic 要求 {@code tool_result} 必须放在 role=user 的消息里
 *       (见 {@link ContentBlock.ToolResult}),所以 user 消息的 content 里
 *       既可能有自然语言,也可能有若干工具结果块。</li>
 *   <li>{@link #ASSISTANT} —— 模型输出侧。content 里通常是
 *       {@link ContentBlock.Text} 与 {@link ContentBlock.ToolUse} 的混合:
 *       模型可以边说边请求调用工具,一轮回复里出现多个 tool_use 是常态。</li>
 * </ul>
 *
 * <p><b>为什么没有 SYSTEM</b>:系统提示在 Anthropic 的请求里是顶层 {@code system} 字段,
 * 与 {@code messages[]} 平级;若在这里加一个 SYSTEM 角色,序列化时就必须在
 * 请求组装处把它从消息列表里摘出来,反而容易漏。因此系统提示由
 * {@code dev.jclaudecode.loop.SystemPrompts} 单独组装,不经过本枚举。
 *
 * <p><b>协作方</b>:{@link Message}(持有角色)、
 * {@code dev.jclaudecode.llm} 的 provider 层(经 {@link #apiName()} 写入请求)。
 */
public enum Role {

    /**
     * 用户侧:自然语言输入,以及回填给模型的工具结果({@link ContentBlock.ToolResult})。
     * {@link #apiName()} 为 {@code "user"}。
     */
    USER,

    /**
     * 模型侧:自然语言回复与工具调用请求({@link ContentBlock.ToolUse})。
     * {@link #apiName()} 为 {@code "assistant"}。
     */
    ASSISTANT;

    /**
     * 本角色在 Anthropic Messages API 请求里的字面量(小写)。
     *
     * @return {@code "user"} 或 {@code "assistant"}
     *
     * @implNote 必须指定 {@link Locale#ROOT}:{@link String#toLowerCase()} 不带 Locale 时
     *           走 JVM 默认 Locale,在土耳其语系({@code tr-TR}/{@code tr}/{@code az})下大写
     *           {@code I} 会映射成无点小写 {@code ı}(U+0131)而非 {@code i}。常量名
     *           {@code ASSISTANT} 含字母 {@code I},在上述 Locale 的 JVM 上会产出
     *           {@code "assıstant"},导致 API 因 role 非法而拒绝整条请求。
     *           {@code USER} 不含 {@code I},不受影响,但仍统一走 {@code Locale.ROOT}
     *           以免将来新增含 {@code I} 的常量时重新踩坑。
     */
    public String apiName() {
        return name().toLowerCase(Locale.ROOT);
    }
}
