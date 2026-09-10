package dev.jclaudecode.tool;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Goal 状态机与 GoalTool(notes/328,学自 soloncode-ref GoalState/GoalTalent)。 */
class GoalStateTest {

    @Test
    void sixStateTransitions() {
        GoalState goal = new GoalState("测试全绿", 3);
        assertEquals(GoalState.Status.PURSUING, goal.status());
        assertTrue(goal.status().isActive());

        // PURSUING → PAUSED → PURSUING
        assertTrue(goal.pause());
        assertEquals(GoalState.Status.PAUSED, goal.status());
        assertTrue(goal.resume());
        assertEquals(GoalState.Status.PURSUING, goal.status());

        // PURSUING → BLOCKED → PURSUING
        assertTrue(goal.markBlocked());
        assertFalse(goal.pause(), "BLOCKED 不可再 pause");
        assertTrue(goal.resume());

        // PURSUING → ACHIEVED(终态)
        assertTrue(goal.achieve());
        assertTrue(goal.status().isTerminal());
        assertFalse(goal.resume(), "终态不可恢复");
        assertFalse(goal.pause());
    }

    @Test
    void iterationLimitAndCounter() {
        GoalState goal = new GoalState("条件", 2);
        assertFalse(goal.isIterationExceeded());
        goal.incrementIterations();
        assertFalse(goal.isIterationExceeded());
        goal.incrementIterations();
        assertTrue(goal.isIterationExceeded());
        assertTrue(goal.markIterationLimited());
        assertTrue(goal.status().isTerminal());
    }

    @Test
    void maxIterationsFloorAtOne() {
        assertEquals(1, new GoalState("c", 0).maxIterations());
        assertEquals(1, new GoalState("c", -5).maxIterations());
    }

    @Test
    void goalToolGetAndComplete() throws Exception {
        GoalState goal = new GoalState("mvn test 通过", 5);
        GoalValidator validator = c -> c.contains("mvn")
                ? GoalValidator.ValidationResult.pass()
                : GoalValidator.ValidationResult.fail("条件不识别");
        GoalTool tool = new GoalTool(() -> goal, validator);

        ToolResult got = tool.invoke(new ToolContext(java.nio.file.Path.of(".")),
                input("get"));
        assertTrue(got.content().contains("目标: mvn test 通过"));
        assertTrue(got.content().contains("迭代: 0/5"));

        ToolResult completed = tool.invoke(new ToolContext(java.nio.file.Path.of(".")),
                input("complete"));
        assertTrue(completed.content().contains("目标达成"));
        assertEquals(GoalState.Status.ACHIEVED, goal.status());
    }

    @Test
    void completeFailsValidationKeepsPursuing() throws Exception {
        GoalState goal = new GoalState("所有测试通过", 5);
        GoalTool tool = new GoalTool(() -> goal, c ->
                GoalValidator.ValidationResult.fail("2 个测试失败"));

        ToolResult result = tool.invoke(new ToolContext(java.nio.file.Path.of(".")),
                input("complete"));
        // 完成声明未通过客观校验 → 退回继续,不得置 ACHIEVED
        assertTrue(result.content().contains("未通过客观校验"));
        assertTrue(result.content().contains("2 个测试失败"));
        assertEquals(GoalState.Status.PURSUING, goal.status());
    }

    @Test
    void blockedStopsAndResumes() throws Exception {
        GoalState goal = new GoalState("条件", 5);
        GoalTool tool = new GoalTool(() -> goal, GoalValidator.noop());

        ToolResult blocked = tool.invoke(new ToolContext(java.nio.file.Path.of(".")),
                input("blocked"));
        assertTrue(blocked.content().contains("阻塞"));
        assertEquals(GoalState.Status.BLOCKED, goal.status());
        assertTrue(goal.resume());
        assertEquals(GoalState.Status.PURSUING, goal.status());
    }

    @Test
    void noActiveGoalThrows() {
        GoalTool tool = new GoalTool(() -> null, GoalValidator.noop());
        ToolException e = org.junit.jupiter.api.Assertions.assertThrows(ToolException.class,
                () -> tool.invoke(new ToolContext(java.nio.file.Path.of(".")), input("get")));
        assertTrue(e.getMessage().contains("没有活跃目标"));
    }

    private static com.fasterxml.jackson.databind.JsonNode input(String action) {
        return com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode()
                .put("action", action);
    }
}
