package dev.jclaudecode.tui;

import dev.jclaudecode.TestProvider;
import dev.jclaudecode.cli.Cli;
import dev.jclaudecode.session.Session;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.ToolRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TUI 侧 {@code /model} 重建路径的注入能力(批次 7 附录 A 发现 2)。
 *
 * <p>此前 {@code Fullscreen.hModel} 硬编码 {@code Providers.fromEnv(name)},而 REPL 已改走
 * 可注入的 {@code Cli.providerForRun} —— 双端漂移导致 TUI 的 /model 在测试里无密钥必抛,
 * 这正是 {@code SessionHooksShareTest} 全篇没有 Fullscreen 触达的根因。
 * 本类不驱动完整终端事件循环(开销大且不确定),而是反射调 {@code hModel} 并断言
 * 「注入的 provider 工厂确实被调用」—— 该断言能直接区分两种实现,无环境依赖。
 */
class FullscreenModelSwitchTest {

    @TempDir
    Path dir;

    @AfterEach
    void restoreFactory() {
        // 静态全局接缝,必须复原,否则污染后续测试
        Cli.providerFactoryForTest(null);
    }

    @Test
    void tuiModelSwitchGoesThroughInjectableProviderFactory() throws Exception {
        TestProvider fake = new TestProvider(false);
        AtomicBoolean factoryCalled = new AtomicBoolean(false);
        Cli.providerFactoryForTest(name -> {
            factoryCalled.set(true);
            return fake;
        });

        Fullscreen app = Fullscreen.forTest(new TestProvider(false), new ToolRegistry(),
                PermissionGate.defaults(), Session.create(dir), dir, false, null);

        Method hModel = Fullscreen.class.getDeclaredMethod("hModel", String.class);
        hModel.setAccessible(true);
        hModel.invoke(app, "/model fake-model");

        assertTrue(factoryCalled.get(),
                "TUI /model 必须走 Cli.providerForRun(可注入出口),不能硬编码 Providers.fromEnv");
        String notice = app.stateForTest().notice;
        assertFalse(notice.startsWith("切换失败"),
                "注入假 provider 后 /model 不应失败,实际 notice = " + notice);
        assertTrue(notice.contains("已切换模型"),
                "应给出成功提示,实际 notice = " + notice);
    }

    @Test
    void tuiModelSwitchWithoutArgumentsReportsCurrentModel() throws Exception {
        Cli.providerFactoryForTest(name -> new TestProvider(false));
        Fullscreen app = Fullscreen.forTest(new TestProvider(false), new ToolRegistry(),
                PermissionGate.defaults(), Session.create(dir), dir, false, null);

        Method hModel = Fullscreen.class.getDeclaredMethod("hModel", String.class);
        hModel.setAccessible(true);
        hModel.invoke(app, "/model");

        assertTrue(app.stateForTest().notice.contains("当前模型"),
                "/model 无参应显示当前模型,不触发切换");
    }
}
