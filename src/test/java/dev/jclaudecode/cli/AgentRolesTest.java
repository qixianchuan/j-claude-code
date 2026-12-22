package dev.jclaudecode.cli;

import dev.jclaudecode.TestPromptTrust;
import dev.jclaudecode.TestProvider;
import dev.jclaudecode.llm.TurnRequest;
import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.tool.PermissionGate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 自定义子代理角色(notes/332,轮12;目录约定学自 soloncode-ref {@code agents/}):
 * 两层加载与覆盖、frontmatter 容错、提示词接线(核心回归点)、系统提示词清单。
 */
class AgentRolesTest {

    @TempDir
    Path dir;

    private void writeRole(Path root, String fileName, String frontmatter, String body) throws IOException {
        Files.createDirectories(root);
        String content = frontmatter == null ? body : "---\n" + frontmatter + "\n---\n" + body;
        Files.writeString(root.resolve(fileName), content, StandardCharsets.UTF_8);
    }

    private static AgentRoles.Role byName(List<AgentRoles.Role> roles, String name) {
        return roles.stream().filter(r -> r.name().equals(name)).findFirst()
                .orElseThrow(() -> new AssertionError("未找到角色: " + name));
    }

    /** 把一轮请求的全部文本消息摊平,用于断言"模型实际看到了什么"。 */
    private static String flatten(TurnRequest request) {
        assertNotNull(request, "子循环必须真的调用了 provider");
        return request.messages().stream()
                .flatMap(m -> m.content().stream())
                .filter(b -> b instanceof ContentBlock.Text)
                .map(b -> ((ContentBlock.Text) b).text())
                .reduce("", (a, b) -> a + "\n" + b);
    }

    // ---- 加载:两层目录 + 覆盖 ----

    @Test
    void globalAndProjectLayersWithProjectOverride() throws IOException {
        Path home = dir.resolve("home");
        writeRole(home.resolve("agents"), "reviewer.md", "description: 全局审查员", "全局正文");
        writeRole(home.resolve("agents"), "writer.md", "description: 全局写作", "写作正文");
        Path proj = dir.resolve("proj");
        writeRole(proj.resolve(".jclaudecode").resolve("agents"),
                "reviewer.md", "description: 项目审查员", "项目正文");

        List<AgentRoles.Role> roles = AgentRoles.loadWithHome(proj, home);

        assertEquals(3, roles.size(), "内置 explore + reviewer + writer");
        assertEquals("项目审查员", byName(roles, "reviewer").description(), "项目级应覆盖全局同名");
        assertEquals("项目正文", byName(roles, "reviewer").body());
        assertEquals("全局写作", byName(roles, "writer").description());
    }

    @Test
    void builtinExploreAlwaysAvailableWithoutAnyFile() {
        List<AgentRoles.Role> roles = AgentRoles.loadWithHome(dir.resolve("proj"), dir.resolve("home"));

        assertEquals(1, roles.size());
        AgentRoles.Role explore = roles.get(0);
        assertEquals(AgentRoles.BUILTIN, explore.name());
        assertNull(explore.file(), "内置角色无定义文件");
        assertTrue(explore.body().isBlank(), "内置角色无追加指令");
    }

    @Test
    void customFileCanReplaceBuiltinExplore() throws IOException {
        Path proj = dir.resolve("proj");
        writeRole(proj.resolve(".jclaudecode").resolve("agents"),
                "explore.md", "description: 我的探索员", "自定义探索指令");

        List<AgentRoles.Role> roles = AgentRoles.loadWithHome(proj, dir.resolve("home"));

        assertEquals(1, roles.size(), "同名文件整体替换内置 explore,不产生重复项");
        assertEquals("自定义探索指令", roles.get(0).body());
        assertNotNull(roles.get(0).file());
    }

    @Test
    void frontmatterNameOverridesFileName() throws IOException {
        Path home = dir.resolve("home");
        writeRole(home.resolve("agents"), "a.md", "name: alpha\ndescription: 甲的说明", "甲正文");

        List<AgentRoles.Role> roles = AgentRoles.loadWithHome(dir.resolve("proj"), home);

        assertEquals("甲的说明", byName(roles, "alpha").description());
        assertEquals("甲正文", byName(roles, "alpha").body());
    }

    @Test
    void nonMarkdownIgnoredAndMalformedFrontmatterTolerated() throws IOException {
        Path home = dir.resolve("home");
        Path agents = home.resolve("agents");
        writeRole(agents, "notes.txt", null, "不是角色");
        writeRole(agents, "plain.md", null, "直接正文");
        Files.writeString(agents.resolve("broken.md"),
                "---\nname: broken\n没有结束符", StandardCharsets.UTF_8);

        List<AgentRoles.Role> roles = AgentRoles.loadWithHome(dir.resolve("proj"), home);

        assertEquals(3, roles.size(), "explore + plain + broken;.txt 被忽略");
        assertEquals("直接正文", byName(roles, "plain").body(), "无 frontmatter 时全文即正文");
        assertTrue(byName(roles, "broken").body().contains("name: broken"),
                "未闭合 frontmatter 降级为纯正文,不丢内容");
    }

    // ---- 提示词接线 ----

    @Test
    void resolvePromptPrefixesCustomRole() throws IOException {
        Path home = dir.resolve("home");
        writeRole(home.resolve("agents"), "reviewer.md", "description: 严格审查", "你是严格的代码审查员。");

        String prefix = AgentRoles.resolvePrompt(
                AgentRoles.loadWithHome(dir.resolve("proj"), home), "reviewer");

        assertTrue(prefix.startsWith("[子代理角色: reviewer — 严格审查]"), "实际前缀: " + prefix);
        assertTrue(prefix.contains("你是严格的代码审查员。"));
        assertTrue(prefix.endsWith("\n\n"), "前缀与子任务提示词之间需有空行分隔");
    }

    @Test
    void resolvePromptEmptyForBuiltinAndNullForUnknown() throws IOException {
        Path home = dir.resolve("home");
        writeRole(home.resolve("agents"), "reviewer.md", "description: 严格审查", "正文");
        List<AgentRoles.Role> roles = AgentRoles.loadWithHome(dir.resolve("proj"), home);

        assertEquals("", AgentRoles.resolvePrompt(roles, "explore"),
                "内置 explore 前缀为空串,不产生提示词噪音");
        assertNull(AgentRoles.resolvePrompt(roles, "nope"));
        assertEquals("explore, reviewer", AgentRoles.names(roles));
    }

    // ---- 系统提示词清单 ----

    @Test
    void roleSectionNullWhenNoCustomRoles() {
        assertNull(AgentRoles.roleSectionWithHome(dir.resolve("proj"), dir.resolve("home")),
                "只有内置 explore 时不注入(避免无谓的提示词膨胀)");
    }

    @Test
    void roleSectionListsCustomRolesWithDefinitionPath() throws IOException {
        Path home = dir.resolve("home");
        writeRole(home.resolve("agents"), "reviewer.md", "description: 严格审查", "正文");

        String section = AgentRoles.roleSectionWithHome(dir.resolve("proj"), home);

        assertNotNull(section);
        assertTrue(section.contains("reviewer"));
        assertTrue(section.contains("严格审查"));
        assertTrue(section.contains("reviewer.md"), "清单必须给出定义文件路径");
        assertTrue(section.contains("explore"), "内置 explore 也在同一份名单里");
    }

    // ---- 子代理运行时接线(端到端:角色指令真的进了子代理提示词) ----

    @Test
    void subAgentRunInjectsRoleInstructionIntoSubPrompt() throws Exception {
        Path proj = dir.resolve("proj");
        writeRole(proj.resolve(".jclaudecode").resolve("agents"),
                "reviewer.md", "description: 严格审查", "你是严格的代码审查员,只挑错不夸奖。");
        TestProvider provider = new TestProvider(false);
        provider.mainReply = "审查结论:发现 1 处问题";
        Path trustFile = dir.resolve("test-trust.json");
        String previousTrust = TestPromptTrust.install(trustFile);
        try {
            TestPromptTrust.trust(proj, trustFile);
            SubAgents sub = new SubAgents(() -> provider, () -> null,
                    PermissionGate.defaults(), proj, proj.resolve(".jclaudecode"));

            String summary = sub.run("reviewer", "看看 PermissionGate 有没有绕过的可能");

            assertEquals("审查结论:发现 1 处问题", summary);
            String seen = flatten(provider.lastMainRequest);
            assertTrue(seen.contains("你是严格的代码审查员,只挑错不夸奖。"),
                    "角色指令必须进入子代理提示词,实际: " + seen);
            assertTrue(seen.contains("看看 PermissionGate 有没有绕过的可能"),
                    "子任务原文不能被角色前缀吃掉");
        } finally {
            TestPromptTrust.restore(previousTrust);
        }
    }

    @Test
    void subAgentRunBuiltinKeepsPromptUnchanged() throws Exception {
        Path proj = dir.resolve("proj");
        TestProvider provider = new TestProvider(false);
        SubAgents sub = new SubAgents(() -> provider, () -> null,
                PermissionGate.defaults(), proj, proj.resolve(".jclaudecode"));

        sub.run("explore", "找一下入口");

        String seen = flatten(provider.lastMainRequest);
        assertTrue(seen.contains("找一下入口"));
        assertFalse(seen.contains("[子代理角色"), "内置 explore 不注入角色前缀,轮3/轮4 行为不变");
    }

    @Test
    void subAgentRunUnknownRoleListsAvailable() {
        Path proj = dir.resolve("proj");
        SubAgents sub = new SubAgents(() -> new TestProvider(false), () -> null,
                PermissionGate.defaults(), proj, proj.resolve(".jclaudecode"));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> sub.run("hacker", "任务"));

        assertTrue(e.getMessage().contains("未知子代理: hacker"), e.getMessage());
        assertTrue(e.getMessage().contains("可用: explore"), e.getMessage());
    }
}
