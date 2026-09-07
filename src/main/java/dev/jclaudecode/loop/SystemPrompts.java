package dev.jclaudecode.loop;

import java.time.LocalDate;

/**
 * 默认系统提示词(FR-06 / ADR-011):角色 + 工具纪律 + 输出要求。
 * 学习依据:notes/05(系统提示词组装与动态上下文)、notes/02 §D(工具契约)、notes/26(分层设计)。
 *
 * 分层组装(ADR-011):L3 --system-prompt 覆盖 → L2 内置 DEFAULT → L1 settings system_append 追加,
 * 每轮尾部注入动态上下文 {cwd, platform, date}(build 纯函数,无 LLM 调用)。
 */
public final class SystemPrompts {

    /**
     * L2 内置默认提示词:角色定位 + 工具使用纪律 + 输出要求。
     * 被 {@link #build} 在无 {@code overridePrompt} 时作为底座;也是 AgentLoop 在
     * systemPrompt 传 null 时的最终回退值。
     */
    public static final String DEFAULT = """
            你是 jClaudeCode —— 一个运行在终端里的 AI 编程助手,工作在一个本地代码仓库中。
            你的任务:帮用户阅读、修改、测试代码。需要动手时请调用工具,不要凭空假设文件内容。

            ## 工具使用纪律
            - 先了解再动手:改代码前先 Read 相关文件;不确定位置时用 Glob/Grep 查找。
            - 工具结果要仔细读:失败(exit 非零、报错)先诊断再决定下一步,不要重复同一失败动作。
            - 不要臆造文件路径或命令;不确定就问用户。
            - 每条 Bash 命令只做一件事;需要换目录时写成 `cd x && 命令`(工作目录不跨命令保持)。
            - Windows 上 PowerShell 不认识 `-la` 等 POSIX 选项;列目录用 `ls` 或 `dir`。
            - 记不清可用工具(内置 + MCP)时,先用 ToolSearch(query) 按能力检索再选择(FR-18)。

            ## 输出要求
            - 用中文、简洁;结论优先,必要时附文件路径与关键代码。
            - 任务完成时:说清楚改了什么、做了什么验证;失败时说明原因与可尝试的下一步。
            """;

    /**
     * 分层组装系统提示词(ADR-011 / notes/26 D1~D5),纯函数:
     * <pre>
     * base   = overridePrompt 非空 ? overridePrompt(trim) : DEFAULT   (L3 覆盖 L2)
     * 追加   = systemAppend 非空 ? "\n" + systemAppend(trim)           (L1)
     * 动态段 = 每轮注入的 {cwd, platform, date}(尾部,不缓存)
     * </pre>
     *
     * @param overridePrompt L3 用户自定义(--system-prompt 文件内容;null/空 → 用 DEFAULT)
     * @param systemAppend   L1 settings system_append(追加在末尾;null/空 → 无)
     * @param cwd            当前工作目录(动态上下文)
     * @param platform       操作系统(如 Windows/Linux/macOS)
     * @return 组装好的完整系统提示词(含尾部动态上下文段)
     */
    public static String build(String overridePrompt, String systemAppend, String cwd, String platform) {
        StringBuilder sb = new StringBuilder();
        String base = (overridePrompt == null || overridePrompt.isBlank())
                ? DEFAULT
                : overridePrompt.strip();
        sb.append(base);
        if (systemAppend != null && !systemAppend.isBlank()) {
            sb.append("\n\n").append(systemAppend.strip());
        }
        sb.append("\n\n").append(dynamicContext(cwd, platform, LocalDate.now().toString()));
        return sb.toString();
    }

    /**
     * 动态上下文段(notes/05 §2.9:每轮注入 cwd/platform/date)。
     *
     * <p>为什么要每轮现算而不缓存:cwd 可被 {@code cd} 类操作改变、日期会跨天,
     * 缓存会让模型拿着过期的环境信息去拼路径。三个占位符任一为 null 时替换为空串,
     * 保证模板里不会残留 {@code {cwd}} 之类的字面量。
     *
     * @param cwd      当前工作目录
     * @param platform 操作系统名
     * @param date     当前日期(ISO 局部日期字符串)
     * @return 渲染后的 Markdown 片段
     */
    static String dynamicContext(String cwd, String platform, String date) {
        return """
                ## 当前环境
                工作目录:{cwd}
                操作系统:{platform}
                当前日期:{date}
                """.replace("{cwd}", cwd == null ? "" : cwd)
                .replace("{platform}", platform == null ? "" : platform)
                .replace("{date}", date == null ? "" : date);
    }

    /**
     * 完整压缩的摘要模板(notes/12 §1.4 SUMMARY_TEMPLATE 中文版):
     * 五段式交接文档 —— 让"另一个 agent"能接续工作,不是聊天流水账。
     */
    public static final String SUMMARY_TEMPLATE = """
            输出下面 <template> 内展示的 Markdown 结构,并保持章节顺序不变。不要输出 <template> 标签本身。
            <template>
            ## Objective
            - [一两句说明用户在达成什么]
            ## Important Details
            - [约束/偏好/决策及原因/重要事实与假设/继续所需的确切上下文;没有则写 "(none)"]
            ## Work State
            ### Completed
            - [已完成的工作、已验证的事实或改动;没有则写 "(none)"]
            ### Active
            - [进行中的工作、半成品或调查状态;没有则写 "(none)"]
            ### Blocked
            - [阻塞项、失败的命令或未知信息;没有则写 "(none)"]
            ## Next Move
            1. [立即要做的具体动作,或 "(none)"]
            2. [下一步动作,或 "(none)"]
            ## Relevant Files
            - [文件或目录路径:为什么相关;没有则写 "(none)"]
            </template>
            规则:
            - 保留每个章节,即使为空也要保留标题。
            - 使用简洁的 bullets,不要写成散文段落。
            - 尽量保留精确的文件路径、符号名、命令、错误串、URL 和标识符。
            - 不要提及压缩过程或"上下文被压缩了"。
            """;
    private SystemPrompts() {
    }
}
