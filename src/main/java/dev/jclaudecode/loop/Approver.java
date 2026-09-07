package dev.jclaudecode.loop;

import com.fasterxml.jackson.databind.JsonNode;
import dev.jclaudecode.tool.ToolSpec;

/**
 * 权限询问的裁决者(FR-20 / notes/13 D3):PermissionGate 判 ASK 时,由交互层实现本接口弹出选择;
 * headless/测试可注入 alwaysAllow/alwaysDeny。拒绝结果以 is_error 回给模型(FR-21)。
 *
 * choose() 支持四档决策(notes/13 D3):
 * ALLOW_ONE(允许一次)/ ALLOW_SESSION(本次会话,存 gate 内存)/ ALLOW_FOREVER(仅 Bash 写项目设置)/
 * DENY(拒绝)。
 *
 * <p>兼容关系:confirm() 是早期的布尔语义(允许/拒绝),choose() 是四档语义。
 * 默认实现是 choose() 委托 confirm()(允许 → ALLOW_ONE,拒绝 → DENY),
 * 因此老实现只需保留 confirm() 即可继续工作;新实现应直接覆盖 choose(),此时 confirm() 不再被调用。
 *
 * <p>决策落地的副作用不在本接口内完成:ALLOW_SESSION / ALLOW_FOREVER 由 AgentLoop 侧写入
 * PermissionGate 内存或项目设置文件,本接口只负责"选了哪一档"。
 */
public interface Approver {

    /**
     * 布尔式裁决(旧语义),供只需"允许/拒绝"两档的实现使用。
     *
     * @param spec  工具契约,用于向用户展示工具名、描述与是否只读
     * @param input 模型给出的原始入参;只读
     * @return true = 允许本次执行;false = 拒绝(拒绝结果以 is_error 回给模型,FR-21)
     */
    boolean confirm(ToolSpec spec, JsonNode input);

    /**
     * 四档决策(交互层 y/s/p/n)。默认实现委托 {@link #confirm} 以兼容旧实现。
     *
     * @param spec  工具契约
     * @param input 模型给出的原始入参;只读
     * @return 用户的选择。<b>不要返回 null</b>:调用方只判断"是否等于 DENY",
     *         null 不等于 DENY,会被当作允许执行,属于静默放行的坑
     * @throws RuntimeException 实现方可抛异常中断本次执行;headless 实现通常返回常量
     */
    default PermissionChoice choose(ToolSpec spec, JsonNode input) {
        return confirm(spec, input) ? PermissionChoice.ALLOW_ONE : PermissionChoice.DENY;
    }

    enum PermissionChoice {
        /** 允许本次执行(不记忆)。 */
        ALLOW_ONE,
        /** 允许并本次会话记住(以此 Tool(exact) 规则入该进程 PermissionGate 内存)。 */
        ALLOW_SESSION,
        /** 永久允许:仅 Bash 命令生效,写入项目设置文件。 */
        ALLOW_FOREVER,
        /** 拒绝。 */
        DENY
    }

    /**
     * 一律允许(四档中的 ALLOW_ONE)。用于 headless、CI 或测试,避免交互阻塞。
     *
     * @return 恒返回允许本次的 Approver
     */
    static Approver alwaysAllow() {
        return (spec, input) -> true;
    }

    /**
     * 一律拒绝。用于验证"被拒时以 is_error 回给模型、循环不中断"的行为(notes/13 D3)。
     *
     * @return 恒返回拒绝的 Approver
     */
    static Approver alwaysDeny() {
        return (spec, input) -> false;
    }
}