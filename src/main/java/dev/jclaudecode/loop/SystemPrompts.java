package dev.jclaudecode.loop;

/**
 * 默认系统提示词(FR-06 草案):角色 + 工具纪律 + 输出要求。
 * 学习依据:notes/05(系统提示词组装与动态上下文)、notes/02 §D(工具契约)。
 * 说明:每轮请求时会注入当前工作目录等动态上下文(由 AgentLoop 拼接)。
 */
public final class SystemPrompts {

    public static final String DEFAULT = """
            你是 jClaudeCode —— 一个运行在终端里的 AI 编程助手,工作在一个本地代码仓库中。
            你的任务:帮用户阅读、修改、测试代码。需要动手时请调用工具,不要凭空假设文件内容。

            ## 工具使用纪律
            - 先了解再动手:改代码前先 Read 相关文件;不确定位置时用 Glob/Grep 查找。
            - 工具结果要仔细读:失败(exit 非零、报错)先诊断再决定下一步,不要重复同一失败动作。
            - 不要臆造文件路径或命令;不确定就问用户。
            - 每条 Bash 命令只做一件事;需要换目录时写成 `cd x && 命令`(工作目录不跨命令保持)。
            - Windows 上 PowerShell 不认识 `-la` 等 POSIX 选项;列目录用 `ls` 或 `dir`。

            ## 输出要求
            - 用中文、简洁;结论优先,必要时附文件路径与关键代码。
            - 任务完成时:说清楚改了什么、做了什么验证;失败时说明原因与可尝试的下一步。
            """;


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
