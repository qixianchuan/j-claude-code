package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;

/**
 * 工具执行层(ADR-003):契约 ToolSpec 用于发给模型,schema 由实现声明式给出。
 * 执行结果统一为 ToolResult 文本(喂回模型的 tool_result);失败抛 ToolException,
 * 由执行器转 is_error 结果(FR-21)。
 *
 * 实现约定:
 * - {@link #spec()} 是无副作用的纯函数,可能在一轮里被反复调用(取 schema、检索、日志),
 *   不要在其中做 IO 或构造昂贵对象;
 * - {@link #invoke} 的入参只有"已经通过 schema 校验"的弱保证,实现仍须自行判空/判越界,
 *   模型给的参数经常缺字段或类型不符({@code JsonNode#path} + {@code asText("")} 是标准写法);
 * - 失败一律抛 {@link ToolException} 并给出模型可读、可据以纠正的消息,不要把
 *   {@code NullPointerException} 之类的底层异常直接抛给模型。
 *
 * 协作:{@link ToolRegistry} 登记与检索;{@link ToolContext} 提供工作目录与文件状态;
 * {@link PermissionGate} 在 invoke 之前裁决是否允许执行。
 */
public interface Tool {

    /**
     * 工具契约:name / description / parameters(JSON Schema) / 能力标记。
     *
     * @return 契约对象;同一实例每次调用应返回等价内容
     */
    ToolSpec spec();

    /**
     * 执行工具。
     *
     * @param ctx   ToolContext:工作目录(cwd)、会话级文件状态(fileState)、
     *              工具内权限询问回调(askPermission,可为 null 表示无交互)
     * @param input 模型给出的工具参数(须符合 spec().parameters() 的 JSON Schema)
     * @return 回填给模型的文本结果
     * @throws ToolException      参数非法、越界、权限被拒等可预期失败
     * @throws IOException        底层 IO 失败
     * @throws InterruptedException 执行被中断(如 Bash 等待子进程)
     */
    ToolResult invoke(ToolContext ctx, JsonNode input) throws ToolException, IOException, InterruptedException;
}
