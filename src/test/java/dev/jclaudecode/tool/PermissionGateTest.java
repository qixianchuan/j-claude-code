package dev.jclaudecode.tool;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
}
