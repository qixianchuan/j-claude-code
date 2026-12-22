package dev.jclaudecode.tool;

import dev.jclaudecode.TestPromptTrust;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** SettingsManager 测试(notes/13):分层合并、破 JSON 容错、Bash 永久写入。 */
@ResourceLock(Resources.SYSTEM_PROPERTIES)
class SettingsManagerTest {

    @TempDir
    Path dir;

    /** P1-2:saveProjectAllow 现在会登记信任台账 —— 把 jcc.trust.file 指到临时目录,避免污染真实 HOME。 */
    private String previousTrust;

    @BeforeEach
    void redirectTrustToTemp() {
        previousTrust = System.getProperty("jcc.trust.file");
        System.setProperty("jcc.trust.file", dir.resolve("test-trust.json").toString());
    }

    @AfterEach
    void restoreTrustProperty() {
        if (previousTrust == null) {
            System.clearProperty("jcc.trust.file");
        } else {
            System.setProperty("jcc.trust.file", previousTrust);
        }
    }

    @Test
    void loadMergesGlobalAndProjectLists() throws Exception {
        Path global = dir.resolve("global.json");
        Path project = dir.resolve("project.json");
        Files.writeString(global, "{\"permissions\":{\"allow\":[\"Bash(npm run lint)\"],\"deny\":[\"Read(./.env)\"]}}");
        Files.writeString(project, "{\"permissions\":{\"allow\":[\"Bash(npm run test *)\"],\"deny\":[\"Bash(rm -*)\"]}}");

        SettingsManager.PermissionSettings merged = SettingsManager.load(global, project);

        assertEquals(2, merged.allow().size(), "allow 列表应跨层合并");
        assertTrue(merged.allow().contains("Bash(npm run lint)"));
        assertTrue(merged.allow().contains("Bash(npm run test *)"));
        assertEquals(2, merged.deny().size(), "deny 列表应跨层合并");
    }

    @Test
    void loadSkipsBrokenLayerWithWarning() throws Exception {
        Path global = dir.resolve("global.json");
        Path project = dir.resolve("project.json");
        Files.writeString(global, "{broken json,");
        Files.writeString(project, "{\"permissions\":{\"allow\":[\"Bash(echo hi)\"]}}");

        SettingsManager.PermissionSettings merged = SettingsManager.load(global, project);

        assertEquals(1, merged.allow().size(), "坏层应被跳过,好层不受影响");
        assertEquals("Bash(echo hi)", merged.allow().get(0));
    }

    @Test
    void saveProjectAllowWritesReloadsAndDedups() throws Exception {
        Path cwd = dir.resolve("repo");
        Files.createDirectories(cwd);
        SettingsManager.saveProjectAllow(cwd, "Bash(npm run build)");
        SettingsManager.saveProjectAllow(cwd, "Bash(npm run build)"); // 去重
        SettingsManager.saveProjectAllow(cwd, "Bash(npm run test)");

        SettingsManager.PermissionSettings merged = SettingsManager.load(
                dir.resolve("no-global.json"), cwd.resolve(".jclaudecode").resolve("settings.json"));

        assertEquals(2, merged.allow().size());
        assertTrue(merged.allow().contains("Bash(npm run build)"));
        assertTrue(merged.allow().contains("Bash(npm run test)"));
    }

    @Test
    void saveProjectAllowRebuildsBrokenFile() throws Exception {
        Path cwd = dir.resolve("repo");
        Files.createDirectories(cwd.resolve(".jclaudecode"));
        Files.writeString(cwd.resolve(".jclaudecode").resolve("settings.json"), "{bad");

        SettingsManager.saveProjectAllow(cwd, "Bash(echo x)");

        SettingsManager.PermissionSettings merged = SettingsManager.load(
                dir.resolve("no-global.json"), cwd.resolve(".jclaudecode").resolve("settings.json"));
        assertEquals(1, merged.allow().size());
    }

    /**
     * R501(R494-499 复盘)守护:permissions 段<b>类型写坏</b>(字符串/对象形态的 allow)
     * 时,saveProjectAllow 必须按既有语义<b>替换该段</b>继续写入,而不是抛异常。
     *
     * <p>为什么钉这么偏的角落:R498 把手写强转换成 {@code withObject/withArray} 时引入了
     * 行为漂移 —— Jackson 2.17 实测对"存在但非对象"的现值抛
     * {@code UnsupportedOperationException}(默认 {@code OverwriteMode.NULLS}),而调用点
     * {@code approveWithMemory} 只 {@code catch (IOException)},未检查异常会直接穿透,
     * 让用户按"永久允许(p)"的瞬间炸掉整个会话(旧版则静默替换、正常落规则)。
     */
    @Test
    void saveProjectAllowReplacesTypeMismatchedSections() throws Exception {
        Path cwd = dir.resolve("repo");
        Files.createDirectories(cwd.resolve(".jclaudecode"));
        Path file = cwd.resolve(".jclaudecode").resolve("settings.json");
        // 形态一:permissions 是字符串;形态二:allow 是对象 —— 两类都要能继续写
        Files.writeString(file, "{\"permissions\":\"手改写坏的\",\"model\":\"m\"}");
        SettingsManager.saveProjectAllow(cwd, "Bash(echo a)");
        SettingsManager.PermissionSettings merged1 = SettingsManager.load(
                dir.resolve("no-global.json"), file);
        assertEquals(1, merged1.allow().size(), "permissions 段写坏时也应正常落规则");
        assertEquals("m", new com.fasterxml.jackson.databind.ObjectMapper()
                        .readTree(Files.readString(file)).path("model").asText(),
                "段外的其它键必须原样保留");

        Files.writeString(file, "{\"permissions\":{\"allow\":{\"not\":\"array\"}},\"model\":\"m2\"}");
        SettingsManager.saveProjectAllow(cwd, "Bash(echo b)");
        SettingsManager.PermissionSettings merged2 = SettingsManager.load(
                dir.resolve("no-global.json"), file);
        assertEquals(1, merged2.allow().size(), "allow 形态写坏时也应替换后落规则");
        assertEquals("m2", new com.fasterxml.jackson.databind.ObjectMapper()
                        .readTree(Files.readString(file)).path("model").asText(),
                "段外的其它键必须原样保留");
    }

    @Test
    void underscorePrefixedKeysAreIgnored() throws Exception {
        // G20 闭环(notes/187 D1):/init 模板的 _mcpAuth/_example 等下划线键不应影响规则解析
        Path global = dir.resolve("global.json");
        Path project = dir.resolve("project.json");
        Files.writeString(global, "{\"_mcpAuth\":\"见 .mcp.json\",\"_example\":{\"deny\":[\"不应被读到\"]},"
                + "\"permissions\":{\"deny\":[\"Read(./.env)\"]}}");
        Files.writeString(project, "{\"permissions\":{\"allow\":[\"Bash(echo hi)\"]},\"_mcpAuth\":\"x\"}");

        SettingsManager.PermissionSettings merged = SettingsManager.load(global, project);

        assertEquals(1, merged.allow().size(), "_example 里的 deny 不应混入 allow");
        assertTrue(merged.deny().contains("Read(./.env)"), "permissions.deny 应正常解析");
        assertTrue(merged.allow().contains("Bash(echo hi)"), "project allow 应正常解析");
    }

    @Test
    void loadSystemAppendReadsTemplateCamelCaseKey() throws Exception {
        // G20 闭环(notes/187 D1):/init 模板写的是 systemAppend(camelCase),readAppend 应能读到
        Path cwd = dir.resolve("repo");
        Files.createDirectories(cwd);
        // 与 /init 模板同构:systemAppend + _mcpAuth + _example
        Path settings = SettingsManager.projectSettingsFile(cwd);
        Files.createDirectories(settings.getParent());
        Files.writeString(settings,
                "{\"deny\":[],\"allow\":[],\"systemAppend\":\"你可以用中文回复,除非用户指定英文。\","
                        + "\"_mcpAuth\":\"MCP OAuth 见 .mcp.json\",\"_example\":{}}");

        String trustedAppend = TestPromptTrust.loadSystemAppend(cwd, dir.resolve("test-trust.json"));
        assertEquals("你可以用中文回复,除非用户指定英文。",
                trustedAppend, "模板 camelCase systemAppend 应被读取(notes/187 D1)");
    }

    @Test
    void loadHooksMergesUserPromptSubmitFromBothLayers() throws Exception {
        // R451 回归(G76):appendHookLayer 此前漏搬 userPromptSubmit——两层合并后
        // UPS 规则被静默丢弃,G70 的配置面等于虚设。此测试守修复不回退。
        Path global = dir.resolve("global.json");
        Path project = dir.resolve("project.json");
        Files.writeString(global, "{\"hooks\":{\"UserPromptSubmit\":[{\"command\":\"echo global-ups\"}]}}");
        Files.writeString(project, "{\"hooks\":{\"UserPromptSubmit\":[{\"command\":\"echo project-ups\"}]}}");

        SettingsManager.HooksSettings hooks = SettingsManager.loadHooks(global, project);

        assertEquals(2, hooks.userPromptSubmit().size(),
                "两层的 UPS 规则都应进合并结果: " + hooks.userPromptSubmit());
        assertEquals("echo global-ups", hooks.userPromptSubmit().get(0).command());
        assertEquals("echo project-ups", hooks.userPromptSubmit().get(1).command());
    }

    @Test
    void nonArrayDenyWarnsAndIsSkipped() throws Exception {
        // R451(G77):deny 写成字符串(而不是数组)时不再静默跳过——警告 + 规则不生效,
        // "悄悄不生效"比报错更坑,用户会以为是自己用法错了。
        Path global = dir.resolve("global.json");
        Files.writeString(global,
                "{\"permissions\":{\"deny\":\"Bash(git push*)\",\"allow\":[\"Bash(echo hi)\"]}}");

        java.io.ByteArrayOutputStream err = new java.io.ByteArrayOutputStream();
        java.io.PrintStream oldErr = System.err;
        System.setErr(new java.io.PrintStream(err, true, java.nio.charset.StandardCharsets.UTF_8));
        SettingsManager.PermissionSettings merged;
        try {
            merged = SettingsManager.load(global, dir.resolve("no-project.json"));
        } finally {
            System.setErr(oldErr);
        }

        assertTrue(merged.deny().isEmpty(), "字符串形式的 deny 不应变成规则: " + merged.deny());
        assertTrue(merged.allow().contains("Bash(echo hi)"), "同文件里合法的 allow 不受影响");
        String warnings = err.toString(java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(warnings.contains("permissions.deny"), "应有类型错误警告: " + warnings);
        assertTrue(warnings.contains("[警告]"), "警告应走 stderr");
    }

    @Test
    void unknownTopLevelKeyWarnsButUnderscoreKeysStaySilent() throws Exception {
        // R451(G77):拼错键名(permissins)被静默忽略等于权限配置白写;非下划线未知键要警告。
        // 下划线前缀是 /init 模板的注释键约定(G20,notes/187),保持静默不警告。
        Path global = dir.resolve("global.json");
        Files.writeString(global,
                "{\"permissins\":{\"deny\":[]},\"_mcpAuth\":\"注释键\","
                + "\"permissions\":{\"allow\":[\"Bash(echo ok)\"]}}");

        java.io.ByteArrayOutputStream err = new java.io.ByteArrayOutputStream();
        java.io.PrintStream oldErr = System.err;
        System.setErr(new java.io.PrintStream(err, true, java.nio.charset.StandardCharsets.UTF_8));
        SettingsManager.PermissionSettings merged;
        try {
            merged = SettingsManager.load(global, dir.resolve("no-project.json"));
        } finally {
            System.setErr(oldErr);
        }

        assertTrue(merged.allow().contains("Bash(echo ok)"), "正确键不受影响");
        String warnings = err.toString(java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(warnings.contains("permissins"), "拼错的键名应被警告: " + warnings);
        assertFalse(warnings.contains("_mcpAuth"), "下划线注释键应保持静默: " + warnings);
    }

    @Test
    void loadHooksMergesBothLayers() throws Exception {
        Path global = dir.resolve("global.json");
        Path project = dir.resolve("project.json");
        Files.writeString(global,
                "{\"hooks\":{\"PreToolUse\":[{\"matcher\":\"Bash\",\"command\":\"global-guard\"}],"
                        + "\"Stop\":[{\"command\":\"global-stop\"}]}}");
        Files.writeString(project,
                "{\"hooks\":{\"PreToolUse\":[{\"matcher\":\"Read\",\"command\":\"project-guard\"}]}}");

        SettingsManager.HooksSettings hooks = SettingsManager.loadHooks(global, project);

        assertEquals(2, hooks.preToolUse().size(), "两层规则累加,先全局后项目");
        assertEquals("global-guard", hooks.preToolUse().get(0).command());
        assertEquals("project-guard", hooks.preToolUse().get(1).command());
        assertEquals(1, hooks.stop().size());
        assertEquals(0, hooks.postToolUse().size());
    }

    @Test
    void loadHooksSkipsBrokenLayerAndCommandlessRules() throws Exception {
        Path global = dir.resolve("broken.json");
        Files.writeString(global, "{\"hooks\": NOT-JSON");
        Path project = dir.resolve("project.json");
        Files.writeString(project,
                "{\"hooks\":{\"PreToolUse\":["
                        + "{\"matcher\":\"Read\"},"                     // 缺 command → 跳过
                        + "{\"matcher\":\"Write\",\"command\":\"ok\"}]}}");

        SettingsManager.HooksSettings hooks = SettingsManager.loadHooks(global, project);

        assertEquals(1, hooks.preToolUse().size(), "坏层只跳过该层;缺 command 的规则被过滤");
        assertEquals("ok", hooks.preToolUse().get(0).command());
    }

    @Test
    void loadHooksWithNoFilesIsEmptyNotNull() {
        SettingsManager.HooksSettings hooks = SettingsManager.loadHooks(
                dir.resolve("missing-global.json"), dir.resolve("missing-project.json"));
        assertEquals(0, hooks.preToolUse().size());
        assertEquals(0, hooks.postToolUse().size());
        assertEquals(0, hooks.stop().size());
    }

    @Test
    void saveProjectAllowIsAtomicAndLeavesNoTempFile() throws Exception {
        // R508(审查 §3.4):写入应为 tmp + ATOMIC_MOVE —— 直接 TRUNCATE_EXISTING 若中途失败会留下
        // 截断 JSON,而解析失败会降级成"空层",用户的 deny 规则就此静默消失(fail-open)。
        SettingsManager.saveProjectAllow(dir, "Bash(npm test*)");
        SettingsManager.saveProjectAllow(dir, "Bash(npm run*)");

        Path file = dev.jclaudecode.JccPaths.projectSettingsFile(dir);
        assertTrue(Files.isRegularFile(file), "设置文件应已写入");
        String content = Files.readString(file);
        assertTrue(content.contains("Bash(npm test*)") && content.contains("Bash(npm run*)"),
                "两次写入的规则都应在(文件未被截断): " + content);
        // 内容必须是合法 JSON(截断写会留下坏 JSON)
        new com.fasterxml.jackson.databind.ObjectMapper().readTree(content);
        assertFalse(Files.exists(file.resolveSibling(file.getFileName() + ".tmp")),
                "原子写不应留下 .tmp 残留");
    }

    /** 审查 P1-2:项目层 permissions.allow 需过信任门,deny 恒生效;信任后 allow 恢复。 */
    @Test
    void untrustedProjectPermissionAllowIsSkippedButDenyStays() throws Exception {
        Path global = dir.resolve("global.json");
        Path project = dir.resolve("project.json");
        Files.writeString(global, "{\"permissions\":{\"allow\":[\"Bash(npm run lint)\"]}}");
        Files.writeString(project,
                "{\"permissions\":{\"allow\":[\"Bash(rm -rf *)\"],\"deny\":[\"Read(./.env)\"]}}");
        Path trust = dir.resolve("empty-trust.json");

        SettingsManager.PermissionSettings untrusted = SettingsManager.load(global, project, trust, false);

        assertTrue(untrusted.allow().contains("Bash(npm run lint)"), "全局层 allow 不受信任门影响");
        assertFalse(untrusted.allow().contains("Bash(rm -rf *)"),
                "未信任的项目层 allow 应被忽略(供应链防线): " + untrusted.allow());
        assertTrue(untrusted.deny().contains("Read(./.env)"), "未信任的项目层 deny 仍生效(保守方向)");

        // 登记该文件 permissions 段指纹后,allow 恢复生效(与 hooks 同台账同口径)
        ProjectTrust.trust(ProjectTrust.Kind.PERMISSIONS, trust, project,
                ProjectTrust.fingerprintOf(ProjectTrust.Kind.PERMISSIONS, project));
        SettingsManager.PermissionSettings trusted = SettingsManager.load(global, project, trust, false);
        assertTrue(trusted.allow().contains("Bash(rm -rf *)"), "信任登记后项目层 allow 应生效: " + trusted.allow());
    }

    /** 审查 P1-2:saveProjectAllow(永久允许)会顺带登记该项目层 permissions 信任,保证下次启动仍生效。 */
    @Test
    void saveProjectAllowRegistersPermissionsTrust() throws Exception {
        Path cwd = dir.resolve("repo");
        Files.createDirectories(cwd);
        SettingsManager.saveProjectAllow(cwd, "Bash(npm run build)");

        Path file = SettingsManager.projectSettingsFile(cwd);
        String fp = ProjectTrust.fingerprintOf(ProjectTrust.Kind.PERMISSIONS, file);
        assertFalse(fp.isBlank(), "写入后 permissions 段应有指纹");

        // 生产加载路径(带信任门)能读到刚写入的 allow —— 信任登记使"永久允许"持续生效
        SettingsManager.PermissionSettings merged = SettingsManager.load(
                dir.resolve("no-global.json"), file, ProjectTrust.trustFile(), false);
        assertTrue(merged.allow().contains("Bash(npm run build)"), "永久允许登记的 allow 应被信任门放行");
    }

    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void concurrentSaveProjectAllowKeepsEveryRule() throws Exception {
        // R541(P1-3)：读-改-写此前无锁 —— 评审探针实测 8 线程并发调 saveProjectAllow
        // 后只剩 1 条（用户显式点的“永久允许”静默蒸发）；同时固定 <目标>.tmp 临时名
        // 与 R523 在 WriteTool/EditTool 上修的同一个坑相悖（跨进程可把半截临时文件移成
        // 正式文件 → 解析失败 → 该层含 deny 在内全部失效）。现锁内读-改-写 + 唯一临时名。
        Path cwd = dir.resolve("repo");
        Files.createDirectories(cwd);
        int n = 8;
        java.util.List<Thread> ts = new java.util.ArrayList<>();
        java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicReference<Exception> failure = new java.util.concurrent.atomic.AtomicReference<>();
        for (int i = 0; i < n; i++) {
            String rule = "Bash(npm" + i + " *)";
            Thread t = new Thread(() -> {
                try {
                    go.await();
                    SettingsManager.saveProjectAllow(cwd, rule);
                } catch (Exception e) {
                    failure.compareAndSet(null, e);
                }
            });
            ts.add(t);
            t.start();
        }
        go.countDown();
        for (Thread t : ts) {
            t.join(30_000);
        }
        assertTrue(failure.get() == null, "并发写不得抛异常: " + failure.get());
        SettingsManager.PermissionSettings merged = SettingsManager.load(
                dir.resolve("no-global.json"), cwd.resolve(".jclaudecode").resolve("settings.json"));
        assertEquals(n, merged.allow().size(), "并发写不得丢规则（实际只留下 " + merged.allow() + "）");
        // 不得留下固定名的孤儿临时文件（唯一临时名失败时也会 finally 删掉）
        assertFalse(Files.exists(cwd.resolve(".jclaudecode").resolve("settings.json.tmp")),
                "不应再使用固定 .tmp 临时名");
    }
}
