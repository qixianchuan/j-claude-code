package dev.jclaudecode.tool;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R516:PiTest 存活点定向清理(PermissionGate)。
 *
 * <p>基线(2026-09-17):三包 1933 变异,杀死 57%,测试强度 66%;本类针对安全关键类
 * 的存活变异逐个写判别性用例 —— 每个用例对应一个"回退即红"的存活点:
 * <ul>
 *   <li>isReadOnlyCommand 的 null/空白守卫(585/589);</li>
 *   <li>isAllowedByAllowRules 的非 Bash 分支(480:路径含 {@code ;} 不得被复合命令
 *       拆段语义误伤)与 null 主值分支(482);</li>
 *   <li>matchRule 的规则工具名前缀校验(674:Edit 规则挡不住 Read 的匹配等于
 *       跨工具放行)、null 主值守卫(677)、null/空白规则跳过(665);</li>
 *   <li>mode() 访问器(return null 存活 = 状态行/面板拿到的模式没人断言)。</li>
 * </ul>
 */
class PermissionGateSurvivorTest {

    // ---- isReadOnlyCommand 守卫(存活点 585/589)----

    @Test
    void readOnlyCommandRejectsNullAndBlank() {
        assertFalse(PermissionGate.isReadOnlyCommand(null), "null 命令必须判非只读");
        assertFalse(PermissionGate.isReadOnlyCommand("   "), "空白命令必须判非只读");
    }

    // ---- isAllowedByAllowRules 分支(存活点 480/482)----

    @Test
    void nonBashPathWithSemicolonIsMatchedAsWholeValue() {
        // 路径里的分号是合法文件名字符;非 Bash 工具不做复合命令拆段,
        // 整串与规则精确匹配即放行(480 的等价替换会让它被拆段后落 ASK)
        PermissionGate gate = new PermissionGate(List.of("Read(/tmp/a;b/c.txt)"), List.of());
        assertEquals(PermissionGate.Verdict.ALLOWED,
                gate.check("Read", "/tmp/a;b/c.txt", false, true),
                "非 Bash 工具的分号路径应按整串匹配规则");
    }

    @Test
    void bareToolRuleAllowsNullPrimary() {
        // 裸工具规则(无括号)只看工具名,主值为 null 也应命中
        PermissionGate gate = new PermissionGate(List.of("Bash"), List.of());
        assertEquals(PermissionGate.Verdict.ALLOWED,
                gate.check("Bash", null, false, true),
                "裸工具规则 + null 主值应命中(482 的替换会让它 NPE)");
    }

    // ---- matchRule 守卫(存活点 674/677/665)----

    @Test
    void ruleToolPrefixMustMatchActualTool() {
        // Edit 的规则不许放行 Read 的同名路径(674 的替换 = 跨工具放行)
        PermissionGate gate = new PermissionGate(List.of("Edit(/tmp/secret)"), List.of());
        assertEquals(PermissionGate.Verdict.ASK,
                gate.check("Read", "/tmp/secret", false, true),
                "规则的工具名前缀不匹配时必须落 ASK");
    }

    @Test
    void parenRuleWithNullPrimaryNeverMatches() {
        // 带参数的规则 + null 主值:拿不到操作内容就不能确认是规则说的那个操作,
        // 必须落 ASK(677 的替换会在规则匹配处 NPE)
        PermissionGate gate = new PermissionGate(List.of("Read(/tmp/x)"), List.of());
        assertEquals(PermissionGate.Verdict.ASK,
                gate.check("Read", null, false, true),
                "带参数规则 + null 主值应落 ASK");
    }

    @Test
    void nullOrBlankRulesAreSkippedWithoutBreaking() {
        // settings.json 手写出的 null/空白规则应被跳过,不能让后续合法规则失效
        // (665 的替换会让 null 规则在 indexOf 处 NPE)
        PermissionGate gate = new PermissionGate();
        gate.addAllowRule(null);
        gate.addAllowRule("  ");
        gate.addAllowRule("Bash(echo hi)");
        assertEquals(PermissionGate.Verdict.ALLOWED,
                gate.check("Bash", "echo hi", false, true),
                "空白/null 规则应被跳过,合法规则仍生效");
    }

    // ---- mode 访问器(存活点:mode return null)----

    @Test
    void modeAccessorReflectsLatestMode() {
        PermissionGate gate = PermissionGate.defaults();
        assertEquals(PermissionGate.Mode.DEFAULT, gate.mode());
        gate.setMode(PermissionGate.Mode.SANDBOX);
        assertEquals(PermissionGate.Mode.SANDBOX, gate.mode());
        gate.setMode(PermissionGate.Mode.ACCEPT_EDITS);
        assertEquals(PermissionGate.Mode.ACCEPT_EDITS, gate.mode());
    }
}
