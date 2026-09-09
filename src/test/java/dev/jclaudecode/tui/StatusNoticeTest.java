package dev.jclaudecode.tui;

import dev.jclaudecode.TestProvider;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.PermissionGate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * /status TUI 侧纯函数测试(notes/203 G26,round 266):
 * statusNotice 是 Fullscreen /status 分支抽出的可测部分——notice 单行拼接口径。
 */
class StatusNoticeTest {

    @Test
    void statusNoticeJoinsLinesWithSeparator(@TempDir Path dir) throws Exception {
        TestProvider provider = new TestProvider(false);
        Session session = Session.create(dir);

        String notice = Fullscreen.statusNotice(provider, session,
                PermissionGate.defaults(), Palette.defaults());

        assertTrue(notice.contains("  ;  "), "各行应以 \"  ;  \" 连接为单行: " + notice);
        assertTrue(notice.contains("provider/model: test / test-model"), "应含 provider/model 行: " + notice);
        assertFalse(notice.contains("\n"), "notice 是单行通道,不应含换行: " + notice);
    }

    @Test
    void statusNoticeThemeComesFromPalette(@TempDir Path dir) throws Exception {
        // 主题取运行期 palette 而非 env(notes/200 D2):plain palette → "theme: plain"
        TestProvider provider = new TestProvider(false);
        Session session = Session.create(dir);

        String notice = Fullscreen.statusNotice(provider, session,
                PermissionGate.defaults(), Palette.plain());

        assertTrue(notice.contains("theme: plain"), "应反映传入 palette 的主题名: " + notice);
    }

    @Test
    void statusNoticeReflectsPlanMode(@TempDir Path dir) throws Exception {
        TestProvider provider = new TestProvider(false);
        Session session = Session.create(dir);
        PermissionGate gate = PermissionGate.defaults();
        gate.setPlanMode(true);

        String notice = Fullscreen.statusNotice(provider, session, gate, Palette.defaults());

        assertTrue(notice.contains("plan(只读探索)"), "plan 模式应反映在权限行: " + notice);
    }
}
