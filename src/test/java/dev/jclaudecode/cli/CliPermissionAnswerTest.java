package dev.jclaudecode.cli;

import dev.jclaudecode.loop.Approver;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 权限提示的答案映射(R539 复审)。
 *
 * <p><b>为什么要专门测这段</b>:它原先内嵌在 REPL 交互循环里,只能靠喂 {@code reader}
 * 驱动整条链路才能验 —— 实际结果就是**零覆盖**(复审实测 tui/cli 两处权限提示都没测试)。
 * 而它恰恰是"模型请求执行命令时,用户到底按了什么才算同意"的唯一裁决点,
 * 错一个分支的代价是"误按回车就授权"。
 *
 * <p>本轮发现并修的缺陷:{@code case "y","yes",""} 让**空行等于允许一次**,
 * 而提示文案 {@code [y=允许一次 / s=本次会话 / p=永久 / n=拒绝]} 从未提到空行。
 * 现在与 TUI 侧(无法识别的键一律 DENY)统一:只有明确写出的 y/yes 才算允许。
 */
class CliPermissionAnswerTest {

    private static Approver.PermissionChoice decode(String answer, boolean bash) {
        return Cli.decodePermissionAnswer(answer, bash);
    }

    @Test
    void blankAnswerIsDenyNotAllow() {
        assertEquals(Approver.PermissionChoice.DENY, decode("", true),
                "空行不等于允许:提示文案没写这个默认,误按回车不应授权");
        assertEquals(Approver.PermissionChoice.DENY, decode(null, true),
                "null(流已关闭)同样按拒绝处理");
        assertEquals(Approver.PermissionChoice.DENY, decode("   ", true),
                "纯空白与空行同义");
    }

    @Test
    void explicitAnswersMapToTheirChoices() {
        assertEquals(Approver.PermissionChoice.ALLOW_ONE, decode("y", true));
        assertEquals(Approver.PermissionChoice.ALLOW_ONE, decode("yes", true));
        assertEquals(Approver.PermissionChoice.ALLOW_SESSION, decode("s", true));
        assertEquals(Approver.PermissionChoice.ALLOW_SESSION, decode("session", true));
        assertEquals(Approver.PermissionChoice.ALLOW_FOREVER, decode("p", true));
        assertEquals(Approver.PermissionChoice.ALLOW_FOREVER, decode("forever", true));
        assertEquals(Approver.PermissionChoice.DENY, decode("n", true));
        assertEquals(Approver.PermissionChoice.DENY, decode("随便什么", true),
                "无法识别一律拒绝,不得默认放行");
    }

    @Test
    void permanentAllowIsBashOnly() {
        assertEquals(Approver.PermissionChoice.DENY, decode("p", false),
                "非 Bash 传 p 必须拒绝:文件修改只允许到会话级(notes/04 §1)");
        assertEquals(Approver.PermissionChoice.DENY, decode("forever", false));
        assertEquals(Approver.PermissionChoice.ALLOW_SESSION, decode("s", false),
                "会话级授权对非 Bash 仍有效");
    }
}
