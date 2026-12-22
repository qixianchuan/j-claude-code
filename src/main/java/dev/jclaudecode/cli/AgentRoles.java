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
 * 自定义子代理角色加载器(notes/332,轮12;目录约定学自 soloncode-ref AgentFlags.getHarnessAgents
 * 的 {@code <home>/agents/} 与 {@code AGENTS.md} 两层查找口径):
 *
 * <ul>
 *   <li><b>文件形态</b>:{@code agents/<名>.md},frontmatter 提供 description,
 *       正文即该角色的追加指令(注入子代理提示词头部)</li>
 *   <li><b>两层目录</b>:全局 {@code ~/.jclaudecode/agents/} + 项目 {@code .jclaudecode/agents/},
 *       同名项目级覆盖;解析容错(缺文件/坏 frontmatter 跳过)</li>
 *   <li><b>安全边界</b>:自定义角色只改"提示词",不改能力——子代理工具集始终是
 *       静态只读集(Read/Glob/Grep/RepoMap),角色文件无法扩权(notes/323 的物理边界不变)</li>
 * </ul>
 *
 * <p>内置角色 {@code explore} 恒可用(无文件的兜底);自定义角色与之并存,
 * 同名文件可整体替换内置 explore 的提示词(定义即数据,notes/323 §1.4)。</p>
 *
 * <p><b>接线</b>({@link SubAgents#run}):一次 {@link #load} 得到角色表 →
 * {@link #resolvePrompt} 取角色前缀拼在子任务提示词头部;未知角色返回 null 由调用方报错列名单。
 * {@link #roleSection} 供系统提示词注入(仅当存在自定义角色),让模型知道 subagent 参数可填哪些名字。</p>
 */
public final class AgentRoles {

    /**
     * 一个子代理角色定义:name 即文件名(去扩展,可被 frontmatter 覆盖),body 为追加指令。
     *
     * @param allowedTools    R476:工具白名单(null=不限;非 null 时只能从只读四件套里
     *                        <b>收窄</b>——白名单机制不可能扩权,安全边界不变)
     * @param disallowedTools R494:工具黑名单(null=不禁)。与白名单<b>正交</b>:
     *                        白名单是"只要这几个",黑名单是"除了这几个"。两者冲突时
     *                        <b>黑名单优先</b>(更严的一侧胜出),同样只可能收窄
     * @param hidden          R494:不在系统提示词的"可用子代理角色"清单里出现(仍可用)。
     *                        角色多了以后,清单本身要占上下文;隐藏是"可用但不占提示词"
     *                        的开关,而不是停用(停用见 {@code enabled})
     * @param model           R496:该角色单独使用的模型名(null/空白=跟随主对话当前模型)。
     *                        <b>只影响该角色的子代理</b>:主 provider 是全局单例语义
     *                        (/{@code model} 切换、状态栏、用量统计都认它),
     *                        临时改它的模型会串味,故另有 model 时另建一个 provider
     * @param enabled         R496:false=停用(不进角色清单、不可派发,但文件保留)。
     *                        与"改扩展名"等价,区别是这个开关<b>可 grep、可批量、可写进模板</b>,
     *                        不必靠"文件名看起来不对"来判断某个角色是不是被停用了
     */
    public record Role(String name, String description, Path file, String body,
                       java.util.List<String> allowedTools,
                       java.util.List<String> disallowedTools,
                       boolean hidden,
                       String model,
                       boolean enabled) {

        /** 七参便捷构造(无 model、启用)。 */
        public Role(String name, String description, Path file, String body,
                    java.util.List<String> allowedTools,
                    java.util.List<String> disallowedTools, boolean hidden) {
            this(name, description, file, body, allowedTools, disallowedTools, hidden, null, true);
        }

        /** 五参便捷构造(只有白名单)。 */
        public Role(String name, String description, Path file, String body,
                    java.util.List<String> allowedTools) {
            this(name, description, file, body, allowedTools, null, false, null, true);
        }

        /** 四参便捷构造(无名单、不隐藏、跟随主模型、启用)。 */
        public Role(String name, String description, Path file, String body) {
            this(name, description, file, body, null, null, false, null, true);
        }
    }

    /** 内置角色名:无自定义文件时恒可用。 */
    public static final String BUILTIN = "explore";

    private static final String BUILTIN_DESCRIPTION = "只读探索型(内置):读代码/检索/汇总";

    private AgentRoles() {
    }

    /**
     * 加载全部角色:内置 explore(无文件时以占位定义出现)+ 全局 + 项目级
     * (项目级同名覆盖),按名称排序。
     *
     * @param cwd 项目工作目录(扫描 {@code cwd/.jclaudecode/agents})
     * @return 角色列表(至少含内置 explore,永不为 null)
     */
    public static List<Role> load(Path cwd) {
        return loadTrusted(cwd, Skills.homeDir());
    }

    /** 测试接缝:显式注入全局根目录(生产路径 {@link Skills#homeDir()})。 */
    static List<Role> loadWithHome(Path cwd, Path globalHome) {
        Map<String, Role> merged = new LinkedHashMap<>();
        // 内置 explore:仅当没有任何同名自定义文件时存在(自定义可整体替换 explore 的提示词)
        merged.put(BUILTIN, new Role(BUILTIN, BUILTIN_DESCRIPTION, null, ""));
        merge(merged, loadDir(globalHome.resolve("agents")));
        merge(merged, loadDir(dev.jclaudecode.JccPaths.projectAssetDir(cwd).resolve("agents")));
        List<Role> list = new ArrayList<>(merged.values());
        list.sort(Comparator.comparing(Role::name));
        return list;
    }

    /** 生产入口：加载全局角色 + 已授权项目级角色（未授权项目文件逐文件跳过）。 */
    private static List<Role> loadTrusted(Path cwd, Path globalHome) {
        Map<String, Role> merged = new LinkedHashMap<>();
        merged.put(BUILTIN, new Role(BUILTIN, BUILTIN_DESCRIPTION, null, ""));
        merge(merged, loadDir(globalHome.resolve("agents")));
        for (Role r : loadDir(dev.jclaudecode.JccPaths.projectAssetDir(cwd).resolve("agents"))) {
            if (r.file() != null && dev.jclaudecode.tool.ProjectTrust.isPromptFileTrusted(r.file())) {
                merged.put(r.name(), r);
            }
        }
        List<Role> list = new ArrayList<>(merged.values());
        list.sort(Comparator.comparing(Role::name));
        return list;
    }

    private static void merge(Map<String, Role> merged, List<Role> from) {
        for (Role r : from) {
            merged.put(r.name(), r);
        }
    }

    /** 扫描一个 agents 目录:<名>.md 形态;解析失败跳过。 */
    private static List<Role> loadDir(Path dir) {
        List<Role> out = new ArrayList<>();
        if (!Files.isDirectory(dir)) {
            return out;
        }
        try (Stream<Path> entries = Files.list(dir)) {
            entries.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".md"))
                    .forEach(p -> {
                        Role r = parse(p);
                        // R496:enabled: false 的角色不进清单 —— 于是既不出现在提示词里,
                        // 也在 resolveRole 报错时的可用名单之外(停用就该彻底看不见)
                        if (r != null && !r.name().isBlank() && r.enabled()) {
                            out.add(r);
                        }
                    });
        } catch (IOException ignore) {
            // 目录不可读视为无角色
        }
        return out;
    }

    /** 解析单个角色文件:frontmatter(name/description 可覆盖文件名)+ 正文;IO 失败返回 null。 */
    static Role parse(Path file) {
        String content;
        try {
            content = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
        String name = Skills.stripExt(file.getFileName().toString());
        String description = "";
        java.util.List<String> allowedTools = null;
        java.util.List<String> disallowedTools = null;
        boolean hidden = false;
        String model = null;
        boolean enabled = true;
        String body = content;
        if (content.startsWith("---")) {
            int end = content.indexOf("\n---", 3);
            if (end > 0) {
                String fm = content.substring(3, end).strip();
                // R544(P3-6)：frontmatter 收尾后没任何换行时 indexOf 返回 -1，
                // 旧写法 substring(0) 会把 frontmatter 自己从全量泄进 body → 被当指令注入系统提示词。
                int bodyStart = content.indexOf('\n', end + 1);
                body = bodyStart < 0 ? "" : content.substring(bodyStart + 1);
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
                    } else if (key.equals("tools")) {
                        // R476:逗号分隔白名单;未知工具名在 SubAgents 侧按"不注册"处理并告警
                        allowedTools = new java.util.ArrayList<>();
                        for (String tn : value.split("[, ]+")) {
                            if (!tn.isBlank()) {
                                allowedTools.add(tn.strip());
                            }
                        }
                    } else if (key.equals("disallowedTools")) {
                        // R494:逗号/空格分隔黑名单(学自 soloncode-ref 的 agents 约定);
                        // 与白名单正交,冲突时黑名单优先——见 Role 的字段说明
                        disallowedTools = new java.util.ArrayList<>();
                        for (String tn : value.split("[, ]+")) {
                            if (!tn.isBlank()) {
                                disallowedTools.add(tn.strip());
                            }
                        }
                    } else if (key.equals("hidden")) {
                        // R494:true/yes/1 视为隐藏(宽松接受,免得用户为大小写踩坑)
                        hidden = value.equalsIgnoreCase("true") || value.equalsIgnoreCase("yes")
                                || value.equals("1");
                    } else if (key.equals("model")) {
                        // R496:该角色单独使用的模型名(空白视为未指定)
                        model = value.isBlank() ? null : value;
                    } else if (key.equals("enabled")) {
                        // R496:只有明确的假值才停用 —— 写错/漏写都当启用,
                        // 免得一个拼错的 key 让角色"凭空消失"
                        enabled = !(value.equalsIgnoreCase("false") || value.equalsIgnoreCase("no")
                                || value.equals("0"));
                    }
                }
            }
        }
        return new Role(name, description, file, body.strip(), allowedTools, disallowedTools,
                hidden, model, enabled);
    }

    /**
     * R476:取角色定义(供 SubAgents 读取 tools 白名单);未知角色返回 null。
     */
    public static Role resolveRole(List<Role> roles, String subagent) {
        for (Role r : roles) {
            if (r.name().equals(subagent)) {
                return r;
            }
        }
        return null;
    }

    /**
     * 角色提示词组装(纯函数,不重扫目录):命中角色返回拼在子任务提示词头部的角色前缀,
     * 未知角色返回 null(调用方报错并列出可用角色)。
     *
     * <p>内置 explore 无正文,前缀为空串(不产生任何提示词噪音)。</p>
     *
     * @param roles     {@link #load} 的结果
     * @param subagent  模型传入的 subagent 名
     * @return 角色前缀(可能为空串);未知角色返回 null
     */
    public static String resolvePrompt(List<Role> roles, String subagent) {
        for (Role r : roles) {
            if (r.name().equals(subagent)) {
                if (r.body().isBlank()) {
                    return ""; // 内置 explore:无追加指令
                }
                return "[子代理角色: " + r.name()
                        + (r.description().isBlank() ? "" : " — " + r.description())
                        + "]\n" + r.body() + "\n\n";
            }
        }
        return null;
    }

    /** 可用角色名单(报错文案用),形如 {@code explore, reviewer}。 */
    static String names(List<Role> roles) {
        StringBuilder sb = new StringBuilder();
        for (Role r : roles) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(r.name());
        }
        return sb.toString();
    }

    /**
     * 生成注入系统提示词的自定义角色清单段(名 + 描述 + 定义文件路径);
     * <b>无自定义角色时返回 null</b>(内置 explore 已由 task 工具描述覆盖,不重复注入)。
     */
    public static String roleSection(Path cwd) {
        return sectionFor(load(cwd));
    }

    /** 测试接缝:显式注入全局根目录。 */
    static String roleSectionWithHome(Path cwd, Path globalHome) {
        return sectionFor(loadWithHome(cwd, globalHome));
    }

    /** 清单段生成核心:仅在存在<b>可见</b>的自定义角色(file != null 且未 hidden)时产出。 */
    private static String sectionFor(List<Role> roles) {
        // R494:hasCustom 只统计可见角色 —— 否则全是 hidden 时会输出一个只有表头的空清单
        List<Role> visible = roles.stream().filter(r -> !r.hidden()).toList();
        boolean hasCustom = visible.stream().anyMatch(r -> r.file() != null);
        if (!hasCustom) {
            return null;
        }
        StringBuilder sb = new StringBuilder("## 可用子代理角色\n\n"
                + "用 task 工具派发子任务时,可用 subagent 参数指定下列角色"
                + "(缺省 explore)。角色只影响子代理的指令风格,子代理始终只有只读工具"
                + "(Read/Glob/Grep/RepoMap),不能改代码或跑命令:\n\n");
        for (Role r : visible) {
            sb.append("- ").append(r.name());
            if (!r.description().isBlank()) {
                sb.append(": ").append(r.description());
            }
            if (r.file() != null) {
                sb.append("(定义文件: ").append(r.file().toAbsolutePath().normalize()).append(")");
            }
            sb.append('\n');
        }
        return sb.toString().strip();
    }
}
