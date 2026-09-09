package dev.jclaudecode.tui;

import dev.jclaudecode.tool.PermissionGate;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * /plan TUI 切换语义测试(notes/204,round 267):
 * planToggle 与 REPL /plan(Cli,ADR-003 D6)同口径——bypass 互斥拒绝,否则切 gate。
 */
class PlanToggleTest {

    @Test
    void toggleOnSwitchesGateAndReturnsOnNotice() {
        PermissionGate gate = PermissionGate.defaults();

        String notice = Fullscreen.planToggle(gate, true);

        assertTrue(gate.isPlanMode(), "应切换 gate 至 plan 模式");
        assertEquals("[plan 模式开:只读探索,不会修改文件]", notice);
    }

    @Test
    void toggleOffSwitchesGateAndReturnsOffNotice() {
        PermissionGate gate = PermissionGate.defaults();
        gate.setPlanMode(true);

        String notice = Fullscreen.planToggle(gate, false);

        assertFalse(gate.isPlanMode(), "应切换 gate 退出 plan 模式");
        assertEquals("[plan 模式关:可正常执行写操作]", notice);
    }

    @Test
    void toggleOnUnderBypassIsRejectedWithoutSwitching() {
        // ADR-003 D6:plan 与 bypass 互斥,bypass 下拒绝开启且不动 gate
        PermissionGate gate = PermissionGate.defaults();
        gate.setBypassAll(true);

        String notice = Fullscreen.planToggle(gate, true);

        assertFalse(gate.isPlanMode(), "拒绝时不得切换 gate");
        assertEquals("[--dangerously-skip-permissions 下不可用 plan 模式]", notice);
    }

    @Test
    void toggleOffUnderBypassStillWorks() {
        // 互斥只约束"开启":bypass 下关闭 plan 不受限(与 REPL 口径一致)
        PermissionGate gate = PermissionGate.defaults();
        gate.setBypassAll(true);
        gate.setPlanMode(true);

        String notice = Fullscreen.planToggle(gate, false);

        assertFalse(gate.isPlanMode(), "bypass 下关闭 plan 应生效");
        assertEquals("[plan 模式关:可正常执行写操作]", notice);
    }
}
