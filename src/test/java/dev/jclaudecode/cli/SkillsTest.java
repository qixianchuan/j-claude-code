package dev.jclaudecode.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Skills 与自定义命令(notes/325,学自 soloncode-ref 的 skills/commands 目录约定)。 */
class SkillsTest {

    @TempDir
    Path dir;

    private void writeSkill(Path root, String name, String frontmatter, String body) throws IOException {
        Path sub = root.resolve(name);
        Files.createDirectories(sub);
        String content = frontmatter == null ? body : "---\n" + frontmatter + "\n---\n" + body;
        Files.writeString(sub.resolve("SKILL.md"), content, StandardCharsets.UTF_8);
    }

    private void writeCommand(Path root, String name, String content) throws IOException {
        Files.createDirectories(root);
        Files.writeString(root.resolve(name + ".md"), content, StandardCharsets.UTF_8);
    }

    @Test
    void loadsSkillsFromGlobalAndProjectWithProjectOverride() throws IOException {
        // 全局:两个技能(经接缝注入,globalHome 即配置根,直接读 <home>/skills)
        Path globalHome = dir.resolve("home");
        Path globalSkills = globalHome.resolve("skills");
        writeSkill(globalSkills, "alpha", "name: alpha\ndescription: 全局技能A", "A 正文");
        writeSkill(globalSkills, "beta", "description: 全局技能B", "B 正文");
        // 项目级:覆盖 alpha
        Path project = dir.resolve("proj");
        Path projectSkills = project.resolve(".jclaudecode").resolve("skills");
        writeSkill(projectSkills, "alpha", "description: 项目级技能A", "A 项目正文");

        var skills = Skills.loadSkillsWithHome(project, globalHome);

        assertEquals(2, skills.size());
        assertEquals("alpha", skills.get(0).name());
        assertEquals("项目级技能A", skills.get(0).description(), "项目级应覆盖全局同名");
        assertEquals("A 项目正文", skills.get(0).body());
        assertEquals("beta", skills.get(1).name());
        assertEquals("全局技能B", skills.get(1).description());
    }

    @Test
    void skillSectionListsNameDescriptionAndPath() throws IOException {
        Path home = dir.resolve("home");
        writeSkill(home.resolve("skills"), "deploy",
                "description: 部署到测试环境", "步骤…");
        String section = Skills.skillSectionWithHome(dir.resolve("proj"), home);
        assertTrue(section.contains("deploy"));
        assertTrue(section.contains("部署到测试环境"));
        assertTrue(section.contains("SKILL.md"), "清单必须给出正文路径供模型按需 Read");
    }

    @Test
    void emptyDirsGiveNullSection() {
        assertNull(Skills.skillSectionWithHome(dir.resolve("p1"), dir.resolve("h1")));
        assertNull(Skills.expandCommand("/nothing", dir.resolve("p1")));
    }

    @Test
    void expandsCommandWithArgsAppended() throws IOException {
        Path home = dir.resolve("home");
        writeCommand(home.resolve("commands"), "tidy",
                "请整理你的记忆:\n1. 去重\n2. 合并");
        String expanded = Skills.expandCommandWithHome("/tidy 顺便删过时条目", dir.resolve("proj"), home);
        assertEquals("请整理你的记忆:\n1. 去重\n2. 合并\n\n顺便删过时条目", expanded);
        // 无参展开
        String noArgs = Skills.expandCommandWithHome("/tidy", dir.resolve("proj"), home);
        assertEquals("请整理你的记忆:\n1. 去重\n2. 合并", noArgs);
    }

    @Test
    void unknownOrNonSlashInputPassesThrough() throws IOException {
        Path home = dir.resolve("home");
        writeCommand(home.resolve("commands"), "known", "内容");
        assertNull(Skills.expandCommandWithHome("/unknown", dir.resolve("proj"), home),
                "未知斜杠命令不误吞,原样走模型对话");
        assertNull(Skills.expandCommandWithHome("普通输入", dir.resolve("proj"), home));
        assertNull(Skills.expandCommandWithHome("/", dir.resolve("proj"), home));
        assertNull(Skills.expandCommandWithHome(null, dir.resolve("proj"), home));
    }

    @Test
    void malformedFrontmatterSkipsGracefully() throws IOException {
        Path home = dir.resolve("home");
        Path skills = home.resolve("skills");
        // 无 frontmatter:回退目录名,正文即全部内容
        writeSkill(skills, "plain", null, "直接正文");
        // frontmatter 未闭合:整个文件视为正文
        Path bad = skills.resolve("broken");
        Files.createDirectories(bad);
        Files.writeString(bad.resolve("SKILL.md"), "---\nname: broken\n没有结束符", StandardCharsets.UTF_8);

        List<Skills.Definition> loaded = Skills.loadSkillsWithHome(dir.resolve("proj"), home);
        assertEquals(2, loaded.size(), "无 frontmatter 的技能不丢;未闭合 frontmatter 降级为纯正文");
        Skills.Definition plain = loaded.stream().filter(d -> d.name().equals("plain")).findFirst().orElseThrow();
        assertEquals("直接正文", plain.body());
        // 未闭合 frontmatter:name 回退目录名,全文(含 --- 行)视为正文
        Skills.Definition broken = loaded.stream().filter(d -> d.name().equals("broken")).findFirst().orElseThrow();
        assertTrue(broken.body().contains("name: broken"));
    }

    // ---------- 自定义命令占位符(notes/382,阶段十一 G69) ----------

    @Test
    void substituteReplacesArgumentsAndPositional() {
        String template = "审查 $1 的 $2 实现,附加说明:$ARGUMENTS";
        assertEquals("审查 AgentLoop 的 diff 实现,附加说明:AgentLoop diff",
                Skills.substitute(template, "AgentLoop diff"));
    }

    @Test
    void substituteFillsMissingPositionalWithEmpty() {
        // 缺位替换为空串(而不是留下 $2 字面量——那会把占位符原样漏给模型)
        assertEquals("只给了 a 和 :", Skills.substitute("只给了 $1 和 $2:$3", "a"));
    }

    @Test
    void substituteDoesNotReprocessDollarSignsInsideArguments() {
        // 替换顺序:$1..$9 先、$ARGUMENTS 后。反过来的话,参数里的 "$1" 会被二次替换改烂。
        assertEquals("echo $1", Skills.substitute("$ARGUMENTS", "echo $1"));
    }

    @Test
    void hasPlaceholderDistinguishesPlainDollar() {
        assertTrue(Skills.hasPlaceholder("$ARGUMENTS"));
        assertTrue(Skills.hasPlaceholder("看 $2"));
        assertFalse(Skills.hasPlaceholder("价格 5$ 或 $(pwd)"), "普通 $ 不该走替换分支");
    }
}
