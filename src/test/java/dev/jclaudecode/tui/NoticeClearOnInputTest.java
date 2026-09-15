package dev.jclaudecode.tui;

import dev.jclaudecode.TestProvider;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 审查 §3.1(round 508):notice 渲染后必须能被输入清掉,否则输入被整行遮蔽(盲打)。
 *
 * <p>notice 会<b>整行取代</b>输入行渲染(见 {@code Layout} 的 {@code inputPrefix}),
 * 此前唯一的清空点是 {@code submit()} —— 执行 {@code /usage}、{@code /help}、{@code /theme}
 * 后敲任意字符,屏幕仍显示旧提示,用户看不到自己在输入什么,直到 ENTER 才"突然"提交。
 */
class NoticeClearOnInputTest {

    @TempDir
    Path dir;

    @Test
    void typingClearsNoticeSoInputBecomesVisible() throws Exception {
        Fullscreen app = Fullscreen.forTest(new TestProvider(false), new ToolRegistry(),
                PermissionGate.defaults(), Session.create(dir), dir, false, null);
        app.stateForTest().notice = "[/usage] 已用 12k tokens";

        app.insertText("hello");

        assertEquals("hello", app.stateForTest().input);
        assertEquals("", app.stateForTest().notice,
                "输入后 notice 必须被清掉,否则输入被旧提示遮蔽(盲打)");
    }
}
