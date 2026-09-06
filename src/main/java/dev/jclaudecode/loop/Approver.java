package dev.jclaudecode.loop;

import com.fasterxml.jackson.databind.JsonNode;
import dev.jclaudecode.tool.ToolSpec;

/**
 * 权限询问的裁决者(FR-20 / notes/13 D3):PermissionGate 判 ASK 时,由交互层实现本接口弹出选择;
 * headless/测试可注入 alwaysAllow/alwaysDeny。拒绝结果以 is_error 回给模型(FR-21)。
 *
 * choose() 支持四档决策(notes/13 D3):
 * ALLOW_ONE(允许一次)/ ALLOW_SESSION(本次会话,存 gate 内存)/ ALLOW_FOREVER(仅 Bash 写项目设置)/
 * DENY(拒绝)。confirm() 保留旧布尔语义,默认委托 choose()(ALLOW_ONE 之外均视为允许本次)。
 */
public interface Approver {

    /** @return true = 允许本次执行;false = 拒绝 */
    boolean confirm(ToolSpec spec, JsonNode input);

    /** 四档决策(交互层 y/s/p/n)。默认实现 = 旧布尔语义。 */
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

    static Approver alwaysAllow() {
        return (spec, input) -> true;
    }

    static Approver alwaysDeny() {
        return (spec, input) -> false;
    }
}