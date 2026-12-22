package dev.jclaudecode.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Skills 与自定义命令加载器(notes/325,学自 soloncode-ref 的
 * ~/.soloncode/{skills,commands}/ 目录约定,零依赖自解析):
 *
 * <ul>
 *   <li><b>技能</b>:{@code skills/<name>/SKILL.md},frontmatter 提供 name/description;
 *       清单注入系统提示词,正文由模型按需 Read(渐进式披露,不占上下文)</li>
 *   <li><b>自定义命令</b>:{@code commands/<name>.md},正文即提示词模板;
 *       用户输入 {@code /name [args]} 时展开为用户消息</li>
 * </ul>
 *
 * <p><b>两层目录</b>:全局 {@code ~/.jclaudecode/} 与项目级 {@code .jclaudecode/};
 * 同名时项目级覆盖全局。解析容错:目录缺失/文件损坏一律跳过,不影响启动。</p>
 */
public final class Skills {

    /** 一个已解析的技能或命令定义。 */
    public record Definition(String name, String description, Path file, String body) {
    }

    private Skills() {
    }

    /**
     * 全局配置根：统一的 `~/.jclaudecode`（优先级 `-Djcc.home` &gt; `JCC_HOME` &gt; `user.home`）。
     *
     * <p>R544(P2-8)：旧实现只读 env、不做 normalize，而 {@code JccPaths.home()} 三级优先 ——
     * {@code JccPaths} 类注释把这条列为待收口症状原文（“JCC_HOME 只在 Skills.homeDir() 生效…
     * 用户搬家只搬了一半”）。两个后果：❢ 用 `-Djcc.home=@TempDir` 隔离的测试里，会话/设置/历史
     * 落在临时目录，但**技能/命令/角色仍读开发机真实 `~/.jclaudecode`** —— 真实用户内容被注入
     * 被测会话的系统提示词；② 真实用户改 `jcc.home` 后只搬一半。
     */
    public static Path homeDir() {
        return dev.jclaudecode.JccPaths.globalAssetDir();
    }

    /** 测试接缝:显式注入全局根目录(生产路径 homeDir() 读 ~/.jclaudecode)；绕过项目提示词信任门。 */
    static List<Definition> loadSkillsWithHome(Path cwd, Path globalHome) {
        return loadSkillsInternal(cwd, globalHome, true);
    }

    private static List<Definition> loadSkillsInternal(Path cwd, Path globalHome, boolean includeUntrustedProject) {
        Map<String, Definition> merged = new LinkedHashMap<>();
        mergeSkills(merged, loadDir(globalHome.resolve("skills")));
        List<Definition> project = loadDir(dev.jclaudecode.JccPaths.projectAssetDir(cwd).resolve("skills"));
        if (includeUntrustedProject) {
            mergeSkills(merged, project);
        } else {
            for (Definition d : project) {
                if (dev.jclaudecode.tool.ProjectTrust.isPromptFileTrusted(d.file())) {
                    merged.put(d.name(), d);
                }
            }
        }
        List<Definition> list = new ArrayList<>(merged.values());
        list.sort(Comparator.comparing(Definition::name));
        return list;
    }

    static String skillSectionWithHome(Path cwd, Path globalHome) {
        return sectionFor(loadSkillsWithHome(cwd, globalHome));
    }

    static String expandCommandWithHome(String input, Path cwd, Path globalHome) {
        return expandFor(input, loadCommandsWithHome(cwd, globalHome));
    }

    static List<Definition> loadCommandsWithHome(Path cwd, Path globalHome) {
        return loadCommandsInternal(cwd, globalHome, true);
    }

    private static List<Definition> loadCommandsInternal(Path cwd, Path globalHome, boolean includeUntrustedProject) {
        Map<String, Definition> merged = new LinkedHashMap<>();
        mergeSkills(merged, loadCommandDir(globalHome.resolve("commands")));
        List<Definition> project = loadCommandDir(dev.jclaudecode.JccPaths.projectAssetDir(cwd).resolve("commands"));
        if (includeUntrustedProject) {
            mergeSkills(merged, project);
        } else {
            for (Definition d : project) {
                if (dev.jclaudecode.tool.ProjectTrust.isPromptFileTrusted(d.file())) {
                    merged.put(d.name(), d);
                }
            }
        }
        List<Definition> list = new ArrayList<>(merged.values());
        list.sort(Comparator.comparing(Definition::name));
        return list;
    }

    /**
     * 加载技能清单:全局 + 项目级,项目级同名覆盖,按名称排序。
     *
     * @param cwd 项目工作目录(扫描 {@code cwd/.jclaudecode/skills})
     * @return 技能定义列表(可能为空,永不为 null)
     */
    public static List<Definition> loadSkills(Path cwd) {
        return loadSkillsInternal(cwd, homeDir(), false);
    }

    private static void mergeSkills(Map<String, Definition> merged, List<Definition> from) {
        for (Definition d : from) {
            merged.put(d.name(), d);
        }
    }

    /** 扫描一个 skills 目录:name/SKILL.md 形态;解析失败跳过。 */
    private static List<Definition> loadDir(Path dir) {
        List<Definition> out = new ArrayList<>();
        if (!Files.isDirectory(dir)) {
            return out;
        }
        try (Stream<Path> entries = Files.list(dir)) {
            entries.filter(Files::isDirectory)
                    .forEach(sub -> {
                        Path skillFile = sub.resolve("SKILL.md");
                        if (!Files.isRegularFile(skillFile)) {
                            return;
                        }
                        Definition d = parseFrontmatter(skillFile);
                        if (d != null && !d.name().isBlank()) {
                            out.add(d);
                        }
                    });
        } catch (IOException ignore) {
            // 目录不可读视为无技能
        }
        return out;
    }

    /**
     * 解析 frontmatter(--- 分隔的 key: value)+ 正文。name 缺失时的回退:
     * SKILL.md 取父目录名(技能目录即技能名),其它取文件名去扩展。
     * 容错:无 frontmatter 视为空描述;IO 失败返回 null。
     */
    static Definition parseFrontmatter(Path file) {
        String content;
        try {
            content = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
        String fallbackName = file.getFileName().toString().equals("SKILL.md")
                ? file.getParent().getFileName().toString()
                : stripExt(file.getFileName().toString());
        String name = fallbackName;
        String description = "";
        String body = content;
        if (content.startsWith("---")) {
            int end = content.indexOf("\n---", 3);
            if (end > 0) {
                String fm = content.substring(3, end).strip();
                body = content.substring(content.indexOf('\n', end + 1) + 1);
                for (String line : fm.split("\n")) {
                    int colon = line.indexOf(':');
                    if (colon <= 0) {
                        continue;
                    }
                    String key = line.substring(0, colon).strip();
                    String value = line.substring(colon + 1).strip();
                    if (key.equals("name") && !value.isBlank()) {
                        name = value;
                    } else if (key.equals("description")) {
                        description = value;
                    }
                }
            }
        }
        return new Definition(name, description, file, body);
    }

    // ---- 自定义命令 ----

    /**
     * 加载自定义命令:全局 + 项目级,项目级同名覆盖,按名称排序。
     */
    public static List<Definition> loadCommands(Path cwd) {
        return loadCommandsInternal(cwd, homeDir(), false);
    }

    private static List<Definition> loadCommandDir(Path dir) {
        List<Definition> out = new ArrayList<>();
        if (!Files.isDirectory(dir)) {
            return out;
        }
        try (Stream<Path> entries = Files.list(dir)) {
            entries.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".md"))
                    .forEach(p -> {
                        Definition d = parseFrontmatter(p);
                        if (d != null && !d.name().isBlank()) {
                            out.add(d);
                        }
                    });
        } catch (IOException ignore) {
            // 目录不可读视为无命令
        }
        return out;
    }

    /**
     * 展开自定义命令:输入形如 {@code /name args} 时,读 commands/&lt;name&gt;.md 正文,
     * args 追加在正文尾部;未命中返回 null(调用方继续走内置命令/模型对话)。
     *
     * @param input 用户原始输入(以 / 开头)
     * @param cwd   项目工作目录
     * @return 展开后的用户消息文本;非自定义命令返回 null
     */
    public static String expandCommand(String input, Path cwd) {
        return expandFor(input, loadCommands(cwd));
    }

    /** 展开核心:在给定命令列表中查 name;正文含占位符时替换,否则维持"正文 + 参数"旧行为。 */
    private static String expandFor(String input, List<Definition> commands) {
        if (input == null || !input.startsWith("/") || input.length() < 2) {
            return null;
        }
        int space = input.indexOf(' ');
        String name = space < 0 ? input.substring(1) : input.substring(1, space);
        String args = space < 0 ? "" : input.substring(space + 1).strip();
        for (Definition d : commands) {
            if (d.name().equals(name)) {
                String body = d.body().strip();
                if (body.indexOf('$') >= 0 && hasPlaceholder(body)) {
                    return substitute(body, args);
                }
                return args.isEmpty() ? body : body + "\n\n" + args;
            }
        }
        return null;
    }

    /** 正文是否真含受支持的占位符(避免为 "$5" 这类普通文本走替换分支)。 */
    static boolean hasPlaceholder(String body) {
        if (body.contains("$ARGUMENTS")) {
            return true;
        }
        for (int i = 1; i <= 9; i++) {
            if (body.contains("$" + i)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 占位符替换(notes/382,阶段十一 G69)。
     *
     * <p>{@code $ARGUMENTS} = 全部参数原样;{@code $1..$9} = 按空白分词后的第 n 个
     * (缺位替换为空串,不保留字面量——否则 {$2} 这种写法会把参数原样漏给模型)。
     *
     * <p><b>替换顺序是有意为之</b>:先 $1..$9,最后 $ARGUMENTS。反过来的话,
     * 用户参数里出现的 "$1" 字面量会被二次替换,把参数内容改烂。
     *
     * <p><b>为什么只在正文确实含占位符时才替换</b>:旧行为是"正文 + 空行 + 参数",
     * 若对所有模板一律走分词替换,既有命令模板的语义会静默改变(少了那段参数尾巴)。
     * 没有占位符 = 用户没要求新语义,就逐字保持旧行为。
     *
     * @param template 命令正文(已 strip)
     * @param args     {@code /<名>} 之后的参数原文
     */
    static String substitute(String template, String args) {
        String[] parts = args.isBlank() ? new String[0] : args.strip().split("\\s+");
        String out = template;
        for (int i = 1; i <= 9; i++) {
            if (i <= parts.length) {
                out = out.replace("$" + i, parts[i - 1]);
            } else {
                out = out.replace("$" + i, "");
            }
        }
        return out.replace("$ARGUMENTS", args);
    }

    /**
     * 生成注入系统提示词的技能清单段(名 + 描述 + 正文路径);
     * 无技能返回 null(不注入)。
     */
    public static String skillSection(Path cwd) {
        return sectionFor(loadSkills(cwd));
    }

    /** 清单段生成核心:名 + 描述 + 正文路径(供模型按需 Read)。 */
    private static String sectionFor(List<Definition> skills) {
        if (skills.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder("## 可用技能\n\n"
                + "以下技能由用户安装。当任务匹配某个技能的描述时,先用 Read 工具读取其 SKILL.md 路径\n"
                + "获取完整指令,再按指令执行:\n\n");
        for (Definition d : skills) {
            sb.append("- ").append(d.name());
            if (!d.description().isBlank()) {
                sb.append(": ").append(d.description());
            }
            sb.append("(指令文件: ").append(d.file().toAbsolutePath().normalize()).append(")\n");
        }
        return sb.toString().strip();
    }

    /** 去扩展名(name.md -> name)。同包加载器 AgentRoles 复用,故为包级可见。 */
    static String stripExt(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot < 0 ? fileName : fileName.substring(0, dot);
    }
}
