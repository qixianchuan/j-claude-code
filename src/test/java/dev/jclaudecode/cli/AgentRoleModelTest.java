package dev.jclaudecode.cli;

import dev.jclaudecode.TestPromptTrust;
import dev.jclaudecode.TestProvider;
import dev.jclaudecode.tool.PermissionGate;
import dev.jclaudecode.tool.ProjectTrust;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R496:agents frontmatter 的 {@code model}(每角色模型)与 {@code enabled}(停用)。
 *
 * <p><b>为什么要端到端断言而不是只测解析</b>:这两个字段的价值全在"被消费"上 ——
 * 解析对了但 {@code run} 里没用它,等于白写。故这里走
 * {@link SubAgents.RoleProviderFactory} 测试接缝,断言
 * <b>"角色声明的 model 真的被用来建 provider,且请求真的发到了那个 provider"</b>。
 *
 * <p>另一条重点:<b>失败必须响</b>。角色写了模型名却启不起来时(名字错/缺密钥),
 * 若悄悄退回主 provider,用户会以为子代理在用便宜模型而实际没有 —— 这种"看起来生效了"
 * 比直接报错难查得多,故单独钉一条反向断言。
 */
class AgentRoleModelTest {

    @TempDir
    Path dir;

    private Path trustFile;
    private String previousTrust;

    @BeforeEach
    void setUpPromptTrust() {
        trustFile = dir.resolve("test-trust.json");
        previousTrust = TestPromptTrust.install(trustFile);
    }

    @AfterEach
    void tearDownPromptTrust() {
        TestPromptTrust.restore(previousTrust);
    }

    private void writeRole(Path agentsDir, String fileName, String frontmatter, String body)
            throws IOException {
        Files.createDirectories(agentsDir);
        Files.writeString(agentsDir.resolve(fileName),
                "---\n" + frontmatter + "\n---\n" + body, StandardCharsets.UTF_8);
        // 第 67 批：项目 agents 属于提示词注入面，测试首次写角色后按真实用户流程登记信任
        ProjectTrust.trustProjectPrompts(trustFile, agentsDir.getParent().getParent());
    }

    private static Path agentsDir(Path proj) {
        return proj.resolve(".jclaudecode").resolve("agents");
    }

    // ---------- model:每角色模型 ----------

    /** 角色声明 model → 另建 provider,且这次派发的请求必须发到"新"provider。 */
    @Test
    void roleModelBuildsDedicatedProviderAndRequestGoesThere() throws Exception {
        Path proj = dir.resolve("proj");
        writeRole(agentsDir(proj), "cheap.md",
                "description: 用便宜模型\nmodel: gpt-4o-mini", "用便宜模型干活。");
        TestProvider mainProvider = new TestProvider(false);
        TestProvider roleProvider = new TestProvider(false);
        roleProvider.mainReply = "子代理结论";
        List<String> requestedModels = new ArrayList<>();
        SubAgents sub = new SubAgents(() -> mainProvider, () -> null, PermissionGate.defaults(),
                proj, proj.resolve(".jclaudecode"),
                model -> {
                    requestedModels.add(model);
                    return roleProvider;
                });

        String summary = sub.run("cheap", "算个东西");

        assertEquals("子代理结论", summary);
        assertEquals(List.of("gpt-4o-mini"), requestedModels,
                "角色声明的 model 必须被用来建 provider");
        assertNotNull(roleProvider.lastMainRequest, "请求必须发到按模型新建的 provider");
        assertNull(mainProvider.lastMainRequest, "主 provider 不该被这次派发碰到");
    }

    /** 角色不写 model → 跟随主 provider(主对话 /model 切换后子代理要跟着走)。 */
    @Test
    void roleWithoutModelFollowsMainProvider() throws Exception {
        Path proj = dir.resolve("proj");
        writeRole(agentsDir(proj), "plain.md", "description: 跟随主模型", "普通角色。");
        TestProvider mainProvider = new TestProvider(false);
        List<String> requestedModels = new ArrayList<>();
        SubAgents sub = new SubAgents(() -> mainProvider, () -> null, PermissionGate.defaults(),
                proj, proj.resolve(".jclaudecode"),
                model -> {
                    requestedModels.add(model);
                    return new TestProvider(false);
                });

        sub.run("plain", "干活");

        assertTrue(requestedModels.isEmpty(), "未声明 model 时不该建新 provider,实际请求: " + requestedModels);
        assertNotNull(mainProvider.lastMainRequest, "未声明 model 时必须用主 provider");
    }

    /**
     * 角色模型启不起来时<b>必须明确失败</b>,绝不静默退回主 provider。
     * 断言点有两个:异常信息要点名到角色与模型;主 provider 不能被偷偷用上。
     */
    @Test
    void failingRoleProviderFailsLoudlyInsteadOfSilentlyFallingBack() throws Exception {
        Path proj = dir.resolve("proj");
        writeRole(agentsDir(proj), "typo.md",
                "description: 模型名写错了\nmodel: gpt-9-nonexistent", "干活。");
        TestProvider mainProvider = new TestProvider(false);
        SubAgents sub = new SubAgents(() -> mainProvider, () -> null, PermissionGate.defaults(),
                proj, proj.resolve(".jclaudecode"),
                model -> {
                    throw new IllegalStateException("缺少 API key");
                });

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> sub.run("typo", "干活"));

        assertTrue(e.getMessage().contains("typo"), "错误要点名是哪个角色: " + e.getMessage());
        assertTrue(e.getMessage().contains("gpt-9-nonexistent"), "错误要点名是哪个模型: " + e.getMessage());
        assertTrue(e.getMessage().contains("缺少 API key"), "要带上底层原因: " + e.getMessage());
        assertNull(mainProvider.lastMainRequest, "失败时绝不能悄悄改用主 provider 跑完");
    }

    @Test
    void modelFrontmatterParsesAndBlankMeansFollow() throws Exception {
        Path proj = dir.resolve("proj");
        writeRole(agentsDir(proj), "a.md", "description: A\nmodel: claude-haiku", "A");
        writeRole(agentsDir(proj), "b.md", "description: B\nmodel:", "B");
        writeRole(agentsDir(proj), "c.md", "description: C", "C");

        List<AgentRoles.Role> roles = AgentRoles.load(proj);

        assertEquals("claude-haiku", AgentRoles.resolveRole(roles, "a").model());
        assertNull(AgentRoles.resolveRole(roles, "b").model(), "空值视为未指定(跟随主模型)");
        assertNull(AgentRoles.resolveRole(roles, "c").model(), "未写 = 未指定");
    }

    // ---------- enabled:停用 ----------

    /** {@code enabled: false} 让角色彻底看不见:不在清单、不可派发。 */
    @Test
    void disabledRoleIsInvisibleAndNotDispatchable() throws Exception {
        Path proj = dir.resolve("proj");
        writeRole(agentsDir(proj), "old.md",
                "description: 已停用\nenabled: false", "老角色。");
        writeRole(agentsDir(proj), "new.md", "description: 在用", "新角色。");

        List<AgentRoles.Role> roles = AgentRoles.load(proj);

        assertNull(AgentRoles.resolveRole(roles, "old"), "停用角色不该被解析出来");
        assertNotNull(AgentRoles.resolveRole(roles, "new"), "未停用的角色照常可用");

        String section = AgentRoles.roleSection(proj);
        assertNotNull(section);
        assertFalse(section.contains("old"), "停用角色不该出现在提示词清单里: " + section);
        assertTrue(section.contains("new"));
    }

    /** 停用是"从名单里消失",派发它应当走"未知子代理"那条可读错误。 */
    @Test
    void dispatchingDisabledRoleReportsUnknown() throws Exception {
        Path proj = dir.resolve("proj");
        writeRole(agentsDir(proj), "off.md", "description: 停用\nenabled: false", "停用角色。");
        SubAgents sub = new SubAgents(() -> new TestProvider(false), () -> null,
                PermissionGate.defaults(), proj, proj.resolve(".jclaudecode"));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> sub.run("off", "干活"));

        assertTrue(e.getMessage().contains("未知子代理: off"), e.getMessage());
        assertFalse(e.getMessage().contains("可用: off"), "停用角色不该出现在可用名单里");
    }

    /**
     * enabled 的取值宽松但方向明确:<b>只有明确的假值才停用</b>,
     * 拼错/漏写都当启用 —— 免得一个笔误让角色"凭空消失"。
     */
    @Test
    void enabledParsesLenientlyButOnlyExplicitFalsyDisables() throws Exception {
        Path proj = dir.resolve("proj");
        writeRole(agentsDir(proj), "f1.md", "enabled: false", "F1");
        writeRole(agentsDir(proj), "f2.md", "enabled: no", "F2");
        writeRole(agentsDir(proj), "f3.md", "enabled: 0", "F3");
        writeRole(agentsDir(proj), "t1.md", "enabled: true", "T1");
        writeRole(agentsDir(proj), "t2.md", "enabled: maybe", "T2");
        writeRole(agentsDir(proj), "t3.md", "", "T3");

        List<AgentRoles.Role> names = AgentRoles.load(proj);

        for (String off : List.of("f1", "f2", "f3")) {
            assertNull(AgentRoles.resolveRole(names, off), off + " 应被停用");
        }
        for (String on : List.of("t1", "t2", "t3")) {
            assertNotNull(AgentRoles.resolveRole(names, on), on + " 应保持启用(宽松解析)");
        }
    }

    /** 全部自定义角色都被停用 → 不注入角色清单段(与 R494 的 hidden 同一处理)。 */
    @Test
    void allDisabledRolesYieldNoSection() throws Exception {
        Path proj = dir.resolve("proj");
        writeRole(agentsDir(proj), "a.md", "enabled: false", "A");
        writeRole(agentsDir(proj), "b.md", "enabled: no", "B");

        assertNull(AgentRoles.roleSection(proj),
                "没有可用自定义角色时不该注入清单段(否则只是白白占上下文)");
    }
}
