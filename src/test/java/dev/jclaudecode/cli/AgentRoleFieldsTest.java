package dev.jclaudecode.cli;

import dev.jclaudecode.tool.GlobTool;
import dev.jclaudecode.tool.GrepTool;
import dev.jclaudecode.tool.ReadTool;
import dev.jclaudecode.tool.RepoMapTool;
import dev.jclaudecode.tool.ToolRegistry;
import dev.jclaudecode.tool.ToolSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R494:子代理角色的 {@code disallowedTools} 与 {@code hidden} 两个 frontmatter 字段。
 *
 * <p><b>为什么必须直接钉住"注册结果"而不是只测解析</b>:解析对了但注册时没用上,
 * 是一种典型的"算出来没被消费"——只测 {@code parse} 的用例在"删掉黑名单分支"时<b>照样绿</b>。
 * 故这里走 {@link SubAgents#registerIfAllowed} 的包可见接缝,断言<b>注册表里最终剩下哪些工具</b>。
 *
 * <p>两个名单的语义都收敛到同一句话:<b>只能收窄,冲突时黑名单优先</b>。
 */
class AgentRoleFieldsTest {

    @TempDir
    Path dir;

    private static List<String> toolNames(ToolRegistry registry) {
        return registry.specs().stream().map(ToolSpec::name).sorted().toList();
    }

    /** 把四个只读工具按角色注册一遍,返回最终注册表。 */
    private static ToolRegistry registryFor(AgentRoles.Role role) {
        ToolRegistry registry = new ToolRegistry();
        SubAgents.registerIfAllowed(registry, role, "Read", new ReadTool());
        SubAgents.registerIfAllowed(registry, role, "Glob", new GlobTool());
        SubAgents.registerIfAllowed(registry, role, "Grep", new GrepTool());
        SubAgents.registerIfAllowed(registry, role, "RepoMap", new RepoMapTool());
        return registry;
    }

    // ---------- disallowedTools:黑名单 ----------

    /** 黑名单单独生效:不写白名单时,黑名单从"默认全给"里减掉指定的那几个。 */
    @Test
    void disallowedToolsNarrowsTheDefaultSet() {
        var role = new AgentRoles.Role("ro", "", null, "", null, List.of("RepoMap"), false);

        assertEquals(List.of("Glob", "Grep", "Read"), toolNames(registryFor(role)),
                "黑名单应从默认四件套里减掉 RepoMap");
    }

    /** <b>冲突时黑名单优先</b>:同一个工具既在白名单又在黑名单,结果必须是不注册(更严的一侧胜出)。 */
    @Test
    void disallowedWinsOverAllowedOnConflict() {
        var role = new AgentRoles.Role("dev", "", null, "",
                List.of("read", "grep"), List.of("grep"), false);

        assertEquals(List.of("Read"), toolNames(registryFor(role)),
                "既 allow 又 deny 时按 deny 处理 —— 冲突必须收敛到更窄的一侧");
    }

    /** 大小写不敏感:frontmatter 里写 `grep` 与工具名 `Grep` 必须能对上。 */
    @Test
    void toolNameMatchingIsCaseInsensitive() {
        var role = new AgentRoles.Role("dev", "", null, "", null, List.of("GREP"), false);

        assertFalse(toolNames(registryFor(role)).contains("Grep"),
                "黑名单匹配应忽略大小写(与白名单同一口径)");
    }

    /** 两个名单都为 null → 四个只读工具全给(既有角色零影响)。 */
    @Test
    void noListsMeansAllReadOnlyTools() {
        var role = new AgentRoles.Role("plain", "", null, "");

        assertEquals(List.of("Glob", "Grep", "Read", "RepoMap"), toolNames(registryFor(role)),
                "未声明任何名单 = 不限,行为与 R494 之前逐字一致");
    }

    /** 黑名单只可能收窄:写一个不存在的工具名不会解锁任何东西。 */
    @Test
    void unknownNameInDisallowedListChangesNothing() {
        var role = new AgentRoles.Role("dev", "", null, "", null, List.of("Write", "Bash"), false);

        assertEquals(List.of("Glob", "Grep", "Read", "RepoMap"), toolNames(registryFor(role)),
                "黑名单里的写工具本来就不在只读四件套里,写错不影响(也绝不可能扩权)");
    }

    // ---------- 解析 ----------

    @Test
    void frontmatterParsesBothLists(@TempDir Path root) throws Exception {
        Path agents = root.resolve(".jclaudecode").resolve("agents");
        Files.createDirectories(agents);
        Files.writeString(agents.resolve("dev.md"),
                "---\nname: dev\ndescription: 开发型\ntools: read, grep\ndisallowedTools: grep, glob\n---\n正文");

        AgentRoles.Role dev = AgentRoles.resolveRole(AgentRoles.loadWithHome(root, Skills.homeDir()), "dev");

        assertNotNull(dev);
        assertEquals(List.of("read", "grep"), dev.allowedTools());
        assertEquals(List.of("grep", "glob"), dev.disallowedTools(), "disallowedTools 应被解析(逗号分隔)");
        assertFalse(dev.hidden(), "未声明 hidden 默认可见");
    }

    // ---------- hidden:不占提示词但可用 ----------

    /** hidden 角色不出现在提示词清单里,但依然可以被派发(它是"不宣传",不是"停用")。 */
    @Test
    void hiddenRoleIsUsableButNotAdvertised() throws Exception {
        Path agents = dir.resolve(".jclaudecode").resolve("agents");
        Files.createDirectories(agents);
        Files.writeString(agents.resolve("secret.md"),
                "---\nname: secret\ndescription: 内部用\nhidden: true\n---\n内部角色");
        Files.writeString(agents.resolve("open.md"),
                "---\nname: open\ndescription: 公开用\n---\n公开角色");

        List<AgentRoles.Role> roles = AgentRoles.loadWithHome(dir, Skills.homeDir());
        String section = AgentRoles.roleSectionWithHome(dir, Skills.homeDir());

        assertNotNull(AgentRoles.resolveRole(roles, "secret"), "hidden 角色仍应可解析/可派发");
        assertNotNull(section);
        assertFalse(section.contains("secret"), "hidden 角色不应出现在提示词清单里: " + section);
        assertTrue(section.contains("open"), "可见角色必须照常列出: " + section);
    }

    /** 全部自定义角色都 hidden 时,清单段必须是 null,而不是一个只有表头的空清单。 */
    @Test
    void allHiddenRolesYieldNoSection() throws Exception {
        Path agents = dir.resolve(".jclaudecode").resolve("agents");
        Files.createDirectories(agents);
        Files.writeString(agents.resolve("a.md"), "---\nname: a\nhidden: yes\n---\nA");
        Files.writeString(agents.resolve("b.md"), "---\nname: b\nhidden: 1\n---\nB");

        assertNull(AgentRoles.roleSectionWithHome(dir, Skills.homeDir()),
                "没有可见的自定义角色时不应注入清单段(否则只是白白占上下文)");
    }

    /** hidden 的取值宽松接受 true/yes/1(免得用户为大小写和写法踩坑)。 */
    @Test
    void hiddenAcceptsCommonTruthySpellings() throws Exception {
        Path agents = dir.resolve(".jclaudecode").resolve("agents");
        Files.createDirectories(agents);
        Files.writeString(agents.resolve("t.md"), "---\nhidden: TRUE\n---\nT");
        Files.writeString(agents.resolve("y.md"), "---\nhidden: Yes\n---\nY");
        Files.writeString(agents.resolve("n.md"), "---\nhidden: nope\n---\nN");

        List<AgentRoles.Role> roles = AgentRoles.loadWithHome(dir, Skills.homeDir());

        assertTrue(AgentRoles.resolveRole(roles, "t").hidden(), "TRUE 应视为隐藏");
        assertTrue(AgentRoles.resolveRole(roles, "y").hidden(), "Yes 应视为隐藏");
        assertFalse(AgentRoles.resolveRole(roles, "n").hidden(), "非真值应视为可见(宽松但不乱判)");
    }
}
