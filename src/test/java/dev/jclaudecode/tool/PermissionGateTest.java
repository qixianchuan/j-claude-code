package dev.jclaudecode.tool;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** PermissionGate 裁决顺序测试(ADR-003 简化规则)。 */
class PermissionGateTest {

    @Test
    void readOnlyCommandIsAutoAllowed() {
        PermissionGate gate = PermissionGate.defaults();
        assertEquals(PermissionGate.Verdict.ALLOWED,
                gate.check("Bash", "ls -la", false, true));
        assertEquals(PermissionGate.Verdict.ALLOWED,
                gate.check("Bash", "git status", false, true));
    }

    @Test
    void writeCommandAsksByDefault() {
        PermissionGate gate = PermissionGate.defaults();
        assertEquals(PermissionGate.Verdict.ASK,
                gate.check("Bash", "rm -rf build", false, true));
    }

    @Test
    void denyRuleWins() {
        PermissionGate gate = PermissionGate.defaults();
        gate.addDenyRule("Bash");
        assertEquals(PermissionGate.Verdict.DENIED,
                gate.check("Bash", "ls", false, true));
    }

    @Test
    void allowRuleWithPrefix() {
        PermissionGate gate = PermissionGate.defaults();
        gate.addAllowRule("Bash(npm run *)");
        assertEquals(PermissionGate.Verdict.ALLOWED,
                gate.check("Bash", "npm run build", false, true));
        assertEquals(PermissionGate.Verdict.ASK,
                gate.check("Bash", "npm install", false, true));
    }

    @Test
    void readOnlyToolInsideCwdAutoAllowed() {
        PermissionGate gate = PermissionGate.defaults();
        assertEquals(PermissionGate.Verdict.ALLOWED,
                gate.check("Read", "src/a.java", true, true));
    }

    @Test
    void bypassAllowsEverythingExceptDeny() {
        PermissionGate gate = PermissionGate.defaults();
        gate.setBypassAll(true);
        assertEquals(PermissionGate.Verdict.ALLOWED,
                gate.check("Bash", "rm -rf build", false, true));
        gate.addDenyRule("Read");
        assertEquals(PermissionGate.Verdict.DENIED,
                gate.check("Read", "x", true, true));
    }

    @Test
    void planModeDeniesWriteToolsButAllowsReads() {
        PermissionGate gate = PermissionGate.defaults();
        // 写工具在普通模式是 ASK;plan 模式下直接 DENIED(ADR-003 round 25 step 2.5)
        assertEquals(PermissionGate.Verdict.ASK,
                gate.check("Edit", "src/a.java", false, true));
        gate.setPlanMode(true);
        assertEquals(true, gate.isPlanMode());
        assertEquals(PermissionGate.Verdict.DENIED,
                gate.check("Edit", "src/a.java", false, true));
        assertEquals(PermissionGate.Verdict.DENIED,
                gate.check("Write", "src/b.java", false, true));
        assertEquals(PermissionGate.Verdict.DENIED,
                gate.check("Bash", "npm install", false, true));
        // 只读照常放行(探索不受阻)
        assertEquals(PermissionGate.Verdict.ALLOWED,
                gate.check("Read", "src/a.java", true, true));
        assertEquals(PermissionGate.Verdict.ALLOWED,
                gate.check("Bash", "ls", false, true)); // 内置只读命令
        // 退出 plan → 恢复正常裁决
        gate.setPlanMode(false);
        assertEquals(PermissionGate.Verdict.ASK,
                gate.check("Edit", "src/a.java", false, true));
    }

    @Test
    void planModeYieldsToBypass() {
        // plan 与 bypass 互斥:bypass 时不进 plan(ADR-003 round 25 D6)
        PermissionGate gate = PermissionGate.defaults();
        gate.setPlanMode(true);
        gate.setBypassAll(true);
        assertEquals(PermissionGate.Verdict.ALLOWED,
                gate.check("Edit", "src/a.java", false, true));
    }

    @Test
    void sessionMemoryAllowsSpecificToolCall() {
        PermissionGate gate = PermissionGate.defaults();
        assertEquals(PermissionGate.Verdict.ASK,
                gate.check("Bash", "npm install", false, true));
        gate.allowForSession("Bash(npm install)");
        assertEquals(PermissionGate.Verdict.ALLOWED,
                gate.check("Bash", "npm install", false, true));
        assertEquals(PermissionGate.Verdict.ASK,
                gate.check("Bash", "npm audit", false, true), "会话记忆只命中具体命令");
    }

    @Test
    void settingsConstructorMergesListsAndDenyWins() {
        PermissionGate gate = new PermissionGate(
                List.of("Bash(npm run *)", "Read(./.env)"), List.of("Read(./.env)"));
        assertEquals(PermissionGate.Verdict.ALLOWED,
                gate.check("Bash", "npm run lint", false, true));
        assertEquals(PermissionGate.Verdict.DENIED,
                gate.check("Read", "./.env", true, true), "deny 压倒 allow");
    }

    @Test
    void matchRuleForms() {
        assertTrue(PermissionGate.matchRule("Read", "Read", "a"));
        assertFalse(PermissionGate.matchRule("Read", "Grep", "a"));
        assertTrue(PermissionGate.matchRule("Read(src)", "Read", "src"));
        assertFalse(PermissionGate.matchRule("Read(src)", "Read", "sr"));
        assertTrue(PermissionGate.matchRule("Bash(npm run *)", "Bash", "npm run dev"));
        assertFalse(PermissionGate.matchRule("Bash(npm run *)", "Bash", "npm install"));
    }
}
