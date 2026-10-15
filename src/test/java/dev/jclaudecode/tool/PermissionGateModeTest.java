package dev.jclaudecode.tool;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 权限模式(notes/338,学自 soloncode-ref 的 plan/acceptEdits/sandbox):
 * acceptEdits 只免确认编辑且不放宽工作区边界;sandbox 是最严档且优先于 bypass。
 */
class PermissionGateModeTest {

    private static PermissionGate gate(PermissionGate.Mode mode) {
        PermissionGate g = PermissionGate.defaults();
        g.setMode(mode);
        return g;
    }

    // ---- acceptEdits ----

    @Test
    void acceptEditsAllowsEditsInsideWorkspaceOnly() {
        PermissionGate g = gate(PermissionGate.Mode.ACCEPT_EDITS);

        assertEquals(PermissionGate.Verdict.ALLOWED,
                g.check("Edit", "src/A.java", false, true), "区内编辑应免确认");
        assertEquals(PermissionGate.Verdict.ALLOWED,
                g.check("Write", "src/B.java", false, true));
        // R523(挂账 1)更正:区外编辑在本模式下仍返回 ALLOWED —— 拒绝方是 Edit/Write
        // 内部的 PathSafety.resolveInside(以可读错误回报,不是询问)。若这里因
        // insideCwd=false 返回 ASK,用户先被问一次、批准后工具照样拒绝,是"假询问"。
        // "边界不放宽"的保证由工具内 resolveInside 承担,集成层回归见
        // PathToolCwdMechanismTest.acceptEditsOutsideEditRejectedByToolWithoutFakeAsk。
        assertEquals(PermissionGate.Verdict.ALLOWED,
                g.check("Edit", "/etc/passwd", false, false),
                "区外编辑的口径是工具内直接拒绝,门不制造假询问(边界并未放宽)");
    }

    @Test
    void acceptEditsNeverSilencesBash() {
        PermissionGate g = gate(PermissionGate.Mode.ACCEPT_EDITS);

        assertEquals(PermissionGate.Verdict.ASK, g.check("Bash", "rm -rf build", false, true),
                "Bash 必须继续逐条确认,不能被'免编辑'顺手带过");
        // 只读命令本来就放行,这是既有规则,与模式无关
        assertEquals(PermissionGate.Verdict.ALLOWED, g.check("Bash", "ls -la", false, true));
    }

    // ---- sandbox ----

    @Test
    void sandboxAllowsReadAndInWorkspaceWrite() {
        PermissionGate g = gate(PermissionGate.Mode.SANDBOX);

        assertEquals(PermissionGate.Verdict.ALLOWED, g.check("Read", "src/A.java", true, true));
        assertEquals(PermissionGate.Verdict.ALLOWED, g.check("Edit", "src/A.java", false, true));
        assertEquals(PermissionGate.Verdict.ALLOWED, g.check("Bash", "ls -la", false, true),
                "只读命令在沙盒里应放行");
    }

    @Test
    void sandboxDeniesEverythingElse() {
        PermissionGate g = gate(PermissionGate.Mode.SANDBOX);

        assertEquals(PermissionGate.Verdict.DENIED, g.check("Bash", "rm -rf build", false, true),
                "写命令必须拒绝(不是询问:沙盒是硬边界)");
        assertEquals(PermissionGate.Verdict.DENIED, g.check("Edit", "/etc/passwd", false, false),
                "工作区外写入拒绝");
        assertEquals(PermissionGate.Verdict.DENIED, g.check("Read", "/etc/passwd", true, false),
                "工作区外读取也拒绝");
    }

    @Test
    void sandboxWinsOverSkipPermissions() {
        PermissionGate g = gate(PermissionGate.Mode.SANDBOX);
        g.setBypassAll(true);

        assertEquals(PermissionGate.Verdict.DENIED, g.check("Bash", "rm -rf /", false, true),
                "沙盒必须优先于 --dangerously-skip-permissions,否则它没有存在意义");
        assertEquals(PermissionGate.Verdict.ALLOWED, g.check("Read", "a.txt", true, true));
    }

    @Test
    void sandboxStillHonorsExplicitDenyRules() {
        PermissionGate g = gate(PermissionGate.Mode.SANDBOX);
        g.addDenyRule("Bash(npm publish*)");

        assertEquals(PermissionGate.Verdict.DENIED, g.check("Bash", "npm publish", false, true),
                "deny 依旧压倒一切");
    }

    // ---- default 行为不变 ----

    @Test
    void defaultModeIsUnchanged() {
        PermissionGate g = PermissionGate.defaults();

        assertEquals(PermissionGate.Verdict.ASK, g.check("Edit", "src/A.java", false, true),
                "默认模式编辑仍需确认(既有行为,不能被新模式改掉)");
        assertEquals(PermissionGate.Verdict.ALLOWED, g.check("Read", "src/A.java", true, true));
    }

    @Test
    void modeNameReflectsState() {
        PermissionGate g = PermissionGate.defaults();
        assertEquals("default", g.modeName());
        g.setMode(PermissionGate.Mode.ACCEPT_EDITS);
        assertEquals("acceptEdits", g.modeName());
        g.setMode(PermissionGate.Mode.SANDBOX);
        assertEquals("sandbox", g.modeName());
        g.setPlanMode(true);
        assertEquals("sandbox", g.modeName(), "plan 与 mode 是两个正交开关,mode 名优先展示");
        g.setMode(null);
        assertEquals("plan", g.modeName(), "回到 default 后,plan 状态才显现");
    }

    @Test
    void unknownModeFallsBackToDefault() {
        PermissionGate g = PermissionGate.defaults();
        g.setMode(PermissionGate.Mode.SANDBOX);
        g.setMode(null);
        assertTrue(g.check("Edit", "src/A.java", false, true) == PermissionGate.Verdict.ASK);
    }
}
