package dev.jclaudecode.loop;

import com.fasterxml.jackson.databind.JsonNode;
import dev.jclaudecode.tool.ToolSpec;

/**
 * 权限询问的裁决者(FR-20):PermissionGate 判 ASK 时,由交互层实现本接口弹出选择;
 * headless/测试可注入 alwaysAllow/alwaysDeny。拒绝结果以 is_error 回给模型(FR-21)。
 */
@FunctionalInterface
public interface Approver {

    /** @return true = 允许本次执行;false = 拒绝 */
    boolean confirm(ToolSpec spec, JsonNode input);

    static Approver alwaysAllow() {
        return (spec, input) -> true;
    }

    static Approver alwaysDeny() {
        return (spec, input) -> false;
    }
}
