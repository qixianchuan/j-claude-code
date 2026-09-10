package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.function.Supplier;

/**
 * Goal 生命周期工具(notes/328,学自 soloncode-ref GoalTalent 的 goal_get/goal_update 合并):
 * 模型查询当前目标状态、声明达成或阻塞。
 *
 * <p><b>完成必须过验证器</b>(参照的核心纪律):update=complete 只触发客观校验,
 * validator 通过才置 ACHIEVED;失败返回失败详情,模型须继续执行——自证完成不可信。</p>
 *
 * <p><b>动态暴露</b>:由 GoalRunner 在 goal 激活时注册进 ToolRegistry、终态后移除
 * (简化参照的 isSupported 动态过滤)。</p>
 */
public final class GoalTool implements Tool {

    private static final ObjectNode PARAMETERS = buildParameters();

    private static ObjectNode buildParameters() {
        ObjectNode action = JsonNodeFactory.instance.objectNode();
        action.put("type", "string");
        action.set("enum", JsonNodeFactory.instance.arrayNode()
                .add("get").add("complete").add("blocked"));
        action.put("description", "get=查询目标状态与剩余迭代;complete=声明目标已达成(将触发客观校验);blocked=声明遇到阻塞(同一困境尝试3次后)");
        ObjectNode props = JsonNodeFactory.instance.objectNode();
        props.set("action", action);
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        node.put("type", "object");
        node.set("properties", props);
        node.set("required", JsonNodeFactory.instance.arrayNode().add("action"));
        return node;
    }

    private final Supplier<GoalState> goalSupplier;
    private final GoalValidator validator;

    public GoalTool(Supplier<GoalState> goalSupplier, GoalValidator validator) {
        this.goalSupplier = goalSupplier;
        this.validator = validator;
    }

    @Override
    public ToolSpec spec() {
        return new ToolSpec("goal",
                "查询或更新当前持续执行目标的状态。目标模式下每完成一轮工作应调用 get 了解剩余迭代;"
                        + "认为目标已达成时调用 complete(会触发客观校验,未通过会继续);"
                        + "同一困境反复失败3次时调用 blocked。",
                PARAMETERS,
                true,   // 状态查询/迁移,无副作用(验证器内部跑测试除外,由 validator 自身裁决)
                false);
    }

    @Override
    public ToolResult invoke(ToolContext ctx, JsonNode input) throws ToolException {
        GoalState goal = goalSupplier.get();
        if (goal == null) {
            throw new ToolException("当前没有活跃目标。");
        }
        String action = input != null && input.hasNonNull("action")
                ? input.get("action").asText().strip() : "get";
        switch (action) {
            case "get" -> {
                return new ToolResult(goal.describe()
                        + (goal.isIterationExceeded() ? " | 迭代已耗尽" : ""));
            }
            case "complete" -> {
                GoalValidator.ValidationResult result = validator.validate(goal.condition());
                if (result.passed()) {
                    boolean ok = goal.achieve();
                    return new ToolResult(ok
                            ? "目标达成(验证通过): " + goal.condition()
                            : "目标不在进行中,无法标记达成(当前: " + goal.status() + ")");
                }
                return new ToolResult("完成声明未通过客观校验,继续执行。校验详情: "
                        + (result.detail().isBlank() ? "(无)" : result.detail()));
            }
            case "blocked" -> {
                boolean ok = goal.markBlocked();
                return new ToolResult(ok
                        ? "已声明阻塞,等待用户 resume。"
                        : "目标不在进行中,无法声明阻塞(当前: " + goal.status() + ")");
            }
            default -> throw new ToolException("action 只支持 get / complete / blocked,收到: " + action);
        }
    }
}
