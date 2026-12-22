package dev.jclaudecode.cli;

import dev.jclaudecode.tool.ProjectTrust;
import dev.jclaudecode.tool.SettingsManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 67 批：项目提示词注入面硬信任门（JCC.md / skills / commands / agents / systemAppend）。
 *
 * <p>逐文件指纹授权：未授权时项目层内容全部跳过且全局层照常生效；{@code /trust-prompts}
 * 两步确认后按文件逐个放行，任一文件内容改动只失效该文件。</p>
 */
@ResourceLock(Resources.SYSTEM_PROPERTIES)
class ProjectPromptsTrustTest {

    @TempDir
    Path dir;

    private String previousHome;
    private String previousTrust;
    private Path project;
    private Path globalHome;
    private Path trustFile;

    @BeforeEach
    void setUp() throws Exception {
        previousHome = System.getProperty("jcc.home");
        previousTrust = System.getProperty("jcc.trust.file");
        project = dir.resolve("proj");
        globalHome = dir.resolve("home");
        trustFile = dir.resolve("trust.json");
        Files.createDirectories(project);
        Files.createDirectories(globalHome);
        System.setProperty("jcc.home", globalHome.toString());
        System.setProperty("jcc.trust.file", trustFile.toString());
    }

    @AfterEach
    void tearDown() {
        restore("jcc.home", previousHome);
        restore("jcc.trust.file", previousTrust);
    }

    private static void restore(String key, String value) {
        if (value == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, value);
        }
    }

    private static Path write(Path root, String relative, String content) throws Exception {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
        return file;
    }

    private void seedGlobalAndProject() throws Exception {
        Path globalAssets = globalHome.resolve(".jclaudecode");
        write(globalAssets, "JCC.md", "全局约定正文");
        write(globalAssets, "settings.json", "{\"systemAppend\":\"全局追加\"}");
        write(globalAssets, "skills/gskill/SKILL.md", "---\nname: gskill\ndescription: gd\n---\n全局技能");
        write(globalAssets, "commands/gcmd.md", "全局命令正文");
        write(globalAssets, "agents/grole.md", "---\ndescription: gd\n---\n全局角色");

        write(project, "JCC.md", "项目根约定正文");
        write(project, "sub/JCC.md", "子目录约定正文");
        write(project, ".jclaudecode/settings.json", "{\"systemAppend\":\"项目追加\"}");
        write(project, ".jclaudecode/skills/pskill/SKILL.md",
                "---\nname: pskill\ndescription: pd\n---\n项目技能");
        write(project, ".jclaudecode/commands/pcmd.md", "项目命令正文 $ARGUMENTS");
        write(project, ".jclaudecode/agents/prole.md", "---\ndescription: pd\n---\n项目角色");
    }

    private static Set<String> skillNames(List<Skills.Definition> defs) {
        Set<String> out = new HashSet<>();
        for (Skills.Definition d : defs) {
            out.add(d.name());
        }
        return out;
    }

    private static Set<String> roleNames(List<AgentRoles.Role> roles) {
        Set<String> out = new HashSet<>();
        for (AgentRoles.Role r : roles) {
            out.add(r.name());
        }
        return out;
    }

    @Test
    void untrustedProjectPromptsAreSkippedWhileGlobalLayerStillLoads() throws Exception {
        seedGlobalAndProject();

        String boot = ProjectContext.bootSection(project);
        assertNotNull(boot);
        assertTrue(boot.contains("全局约定正文"), boot);
        assertFalse(boot.contains("项目根约定正文"), "未授权的项目 JCC.md 不得进入系统提示: " + boot);
        assertNull(ProjectContext.subdirectorySectionTrusted(
                        project, project.resolve("sub/a.txt"), new HashSet<>()),
                "未授权的子目录 JCC.md 不得按需注入");

        Set<String> skills = skillNames(Skills.loadSkills(project));
        assertTrue(skills.contains("gskill"), "全局技能始终生效: " + skills);
        assertFalse(skills.contains("pskill"), "未授权项目技能应跳过: " + skills);

        Set<String> commands = skillNames(Skills.loadCommands(project));
        assertTrue(commands.contains("gcmd"));
        assertFalse(commands.contains("pcmd"));
        assertEquals("全局命令正文", Skills.expandCommand("/gcmd", project));
        assertNull(Skills.expandCommand("/pcmd hello", project), "未授权项目命令不得展开");

        Set<String> roles = roleNames(AgentRoles.load(project));
        assertTrue(roles.contains("grole"));
        assertFalse(roles.contains("prole"));
        String roleSection = AgentRoles.roleSection(project);
        assertTrue(roleSection != null && roleSection.contains("grole") && !roleSection.contains("prole"),
                "角色清单只应出现已授权的全局角色: " + roleSection);

        SettingsManager.PromptSettings prompt = SettingsManager.loadSystemAppend(project);
        assertEquals("全局追加", prompt.systemAppend(), "未授权项目 systemAppend 应回退全局层");
    }

    @Test
    void trustedPromptsArePerFileAndModificationRevokesOnlyThatFile() throws Exception {
        seedGlobalAndProject();
        Path pcmd = project.resolve(".jclaudecode/commands/pcmd.md");

        String confirm = Cli.handleTrustPrompts(project, trustFile);
        assertTrue(confirm.contains("已信任") && confirm.contains("下次启动生效"), confirm);
        assertTrue(confirm.contains("pcmd.md") && confirm.contains("pskill"), "预览应列出授权文件: " + confirm);

        String boot = ProjectContext.bootSection(project);
        assertTrue(boot.contains("项目根约定正文") && boot.contains("全局约定正文"), boot);
        String sub = ProjectContext.subdirectorySectionTrusted(
                project, project.resolve("sub/a.txt"), new HashSet<>());
        assertNotNull(sub);
        assertTrue(sub.contains("子目录约定正文"), sub);

        assertTrue(skillNames(Skills.loadSkills(project)).contains("pskill"));
        assertTrue(skillNames(Skills.loadCommands(project)).contains("pcmd"));
        assertEquals("项目命令正文 运行", Skills.expandCommand("/pcmd 运行", project));
        assertTrue(roleNames(AgentRoles.load(project)).contains("prole"));
        assertEquals("项目追加", SettingsManager.loadSystemAppend(project).systemAppend());

        // 修改一个文件后：只有该文件失效，其余文件仍保持授权（逐文件指纹，不是整仓布尔开关）
        Files.writeString(pcmd, "项目命令被改了 $ARGUMENTS");
        assertNull(Skills.expandCommand("/pcmd 运行", project), "文件改动后该命令应立刻回到未授权");
        assertTrue(skillNames(Skills.loadSkills(project)).contains("pskill"),
                "其它未改动文件仍应保持已授权");
        assertTrue(roleNames(AgentRoles.load(project)).contains("prole"));
        assertEquals("项目追加", SettingsManager.loadSystemAppend(project).systemAppend());
    }

    @Test
    void previewAndConfirmFollowTwoStepInformedConsentAndTuiRefusesBlindConfirm() throws Exception {
        seedGlobalAndProject();

        String preview = Cli.handleTrustPrompts(project, trustFile, false);
        assertTrue(preview.contains("尚未授权"), preview);
        assertTrue(preview.contains("/trust-prompts confirm"), preview);
        assertTrue(preview.contains("JCC.md") && preview.contains("pcmd.md"), "预览必须列出注入面: " + preview);
        assertFalse(Files.exists(trustFile), "预览绝不能写台账");

        SlashOutput tuiConfirm = SlashHandlers.trustPrompts(project, "/trust-prompts confirm", false, trustFile);
        assertTrue(tuiConfirm.notice().contains("TUI 不展示授权原文"), tuiConfirm.notice());
        assertFalse(Files.exists(trustFile), "TUI 盲 confirm 不得落账");

        SlashOutput tuiPreview = SlashHandlers.trustPrompts(project, "/trust-prompts", false, trustFile);
        assertTrue(tuiPreview.notice().contains("尚未授权"), tuiPreview.notice());
        assertFalse(tuiPreview.notice().contains("\n"), "TUI notice 应为单行");

        String confirm = Cli.handleTrustPrompts(project, trustFile, true);
        assertTrue(confirm.contains("已信任") && confirm.contains("下次启动生效"), confirm);
        assertTrue(Files.isRegularFile(trustFile), "confirm 后应落台账");

        String again = Cli.handleTrustPrompts(project, trustFile, false);
        assertTrue(again.contains("无需重复授权"), "全部已信任后应幂等: " + again);

        Path empty = dir.resolve("empty-project");
        Files.createDirectories(empty);
        assertTrue(Cli.handleTrustPrompts(empty, trustFile, false).contains("无需授权"),
                "没有任何提示词文件的项目应明确无需授权");
    }

    @Test
    void projectPromptFilesEnumeratesInjectionSurfaceButSkipsGitDirectory() throws Exception {
        seedGlobalAndProject();
        write(project, ".git/JCC.md", "git 内部文件不算项目约定");

        List<Path> files = ProjectTrust.projectPromptFiles(project);

        assertTrue(files.stream().anyMatch(p -> p.endsWith("JCC.md") && p.getParent().equals(project.normalize())),
                files.toString());
        assertTrue(files.stream().anyMatch(p -> p.endsWith(Path.of("sub", "JCC.md"))), files.toString());
        assertTrue(files.stream().anyMatch(p -> p.endsWith(Path.of("pskill", "SKILL.md"))), files.toString());
        assertTrue(files.stream().anyMatch(p -> p.endsWith("pcmd.md")), files.toString());
        assertTrue(files.stream().anyMatch(p -> p.endsWith("prole.md")), files.toString());
        assertFalse(files.stream().anyMatch(p -> p.toString().contains(".git")), "应跳过 .git 目录");
    }

    @Test
    void envFlagParsingOnlyAcceptsExplicitTruthyValues() {
        assertTrue(ProjectTrust.promptsExplicitlyTrusted(Map.of("JCC_TRUST_PROJECT_PROMPTS", "1")));
        assertTrue(ProjectTrust.promptsExplicitlyTrusted(Map.of("JCC_TRUST_PROJECT_PROMPTS", " TRUE ")));
        assertFalse(ProjectTrust.promptsExplicitlyTrusted(Map.of()));
        assertFalse(ProjectTrust.promptsExplicitlyTrusted(Map.of("JCC_TRUST_PROJECT_PROMPTS", "0")));
        assertFalse(ProjectTrust.promptsExplicitlyTrusted(null));
    }
}
