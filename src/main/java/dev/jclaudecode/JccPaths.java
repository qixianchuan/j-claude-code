package dev.jclaudecode;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 全仓唯一的路径与配置根(notes/379,阶段十一 G63/G65)。
 *
 * <p><b>为什么要有这个类</b>:此前各模块各自拼路径,导致两个真实缺陷——
 * <ol>
 *   <li>{@code JCC_HOME} 只在 {@code Skills.homeDir()} 生效,会话/设置/历史仍硬编码
 *       {@code user.home}——用户"搬家只搬了一半";</li>
 *   <li>项目层同时存在 {@code .jcc/}(设置、子代理会话)与 {@code .jclaudecode/}
 *       (技能/命令/角色/记忆/清单/检查点/任务)两套前缀,且 {@code /init} 只建前者、
 *       却要用户往后放后者——首启体验自相矛盾。</li>
 * </ol>
 *
 * <p><b>统一后的口径(一条规则)</b>:
 * <pre>
 *   {@code .jclaudecode/}  = 配置与扩展(用户可读可写:settings/JCC.md/MEMORY.md/
 *                             skills/commands/agents/…)
 *   {@code .jcc/}          = 程序内部数据(会话转写/输入历史),用户不必关心
 * </pre>
 * 全局根为 {@code JCC_HOME} 或 {@code user.home};项目层只有 {@code .jclaudecode/},
 * 旧项目 {@code .jcc/settings.json} <b>兼容读</b>({@link #projectSettingsForRead}),
 * 不搬数据、不做破坏性迁移。
 *
 * <p><b>红线</b>:本类只算路径、不建目录、不读内容(建目录是 {@code /init} 的职责);
 * 除兼容读所需的 {@code isRegularFile} 探测外无任何 IO。
 */
public final class JccPaths {

    /** 配置与扩展目录名(全局与项目层同名,记住它比记住两套前缀容易)。 */
    public static final String ASSET_DIR = ".jclaudecode";
    /** 程序内部数据目录名(仅全局层存在)。 */
    public static final String DATA_DIR = ".jcc";

    private JccPaths() {
    }

    /**
     * 全局根:系统属性 {@code jcc.home} &gt; {@code JCC_HOME} 环境变量 &gt; {@code user.home}。
     *
     * <p><b>为什么要有系统属性这一层</b>(round 493):此前只有环境变量一条路,
     * 而环境变量在测试 JVM 里不好设 —— 于是测试用 {@code @TempDir} 当 cwd 时,
     * 每个临时路径都哈希出一个项目目录,写进<b>真实</b>的 {@code ~/.jcc/projects}。
     * 实测一台机器上累积到 <b>12861 个目录、其中 7227 个是空壳</b>。
     * 有了这一层,构建工具一次配置就把全量测试的数据根挪到 {@code target/} 下
     * (见 pom.xml 的 surefire 配置),不必改上百个测试文件。
     *
     * <p>顺序是"属性 &gt; 环境变量":属性是显式指定(测试/脚本),环境变量是用户环境默认值。
     *
     * @return 生效的全局根
     */
    public static Path home() {
        String override = System.getProperty("jcc.home");
        if (override != null && !override.isBlank()) {
            return Path.of(override.strip());
        }
        String home = System.getenv("JCC_HOME");
        return Path.of(home != null && !home.isBlank() ? home.strip() : System.getProperty("user.home"));
    }

    /** 全局扩展根:{@code <home>/.jclaudecode}(技能/命令/角色/记忆/JCC.md/设置)。 */
    public static Path globalAssetDir() {
        return globalAssetDir(home());
    }

    /** 测试接缝:显式注入 home,避免改系统属性/环境变量。 */
    public static Path globalAssetDir(Path home) {
        return home.toAbsolutePath().normalize().resolve(ASSET_DIR);
    }

    /** 全局数据根:{@code <home>/.jcc}(会话转写/输入历史)。 */
    public static Path globalDataDir() {
        return home().resolve(DATA_DIR);
    }

    /** 全局设置文件(新位置)。 */
    public static Path globalSettingsFile() {
        return globalSettingsFile(home());
    }

    /** 测试接缝:显式注入 home 的全局设置路径。 */
    public static Path globalSettingsFile(Path home) {
        return globalAssetDir(home).resolve("settings.json");
    }

    /** 旧全局设置文件(兼容读)。 */
    public static Path legacyGlobalSettingsFile() {
        return globalDataDir().resolve("settings.json");
    }

    /** 输入历史文件。 */
    public static Path globalHistoryFile() {
        return globalDataDir().resolve("history");
    }

    /**
     * 项目层 hooks 的信任台账(审查 round 488):记录"哪些项目的 hooks 段已被用户确认"。
     *
     * <p>放在全局扩展根而非项目内——信任是<b>用户对某个项目</b>的授权,
     * 必须存在用户自己的目录里,否则不可信仓库可以自己把授权文件一起提交进来。
     */
    public static Path globalTrustFile() {
        return globalAssetDir().resolve("trust.json");
    }

    /** 会话转写根。 */
    public static Path sessionsRoot() {
        return globalDataDir().resolve("projects");
    }

    /** 项目配置与扩展根:{@code <cwd>/.jclaudecode}。 */
    public static Path projectAssetDir(Path cwd) {
        return cwd.toAbsolutePath().normalize().resolve(ASSET_DIR);
    }

    /** 旧项目配置根:{@code <cwd>/.jcc}(仅兼容读)。 */
    public static Path legacyProjectDir(Path cwd) {
        return cwd.toAbsolutePath().normalize().resolve(DATA_DIR);
    }

    /** 项目设置文件(新位置,写入目标)。 */
    public static Path projectSettingsFile(Path cwd) {
        return projectAssetDir(cwd).resolve("settings.json");
    }

    /** 旧项目设置文件(兼容读)。 */
    public static Path legacyProjectSettingsFile(Path cwd) {
        return legacyProjectDir(cwd).resolve("settings.json");
    }

    /**
     * 项目设置的<b>读取</b>路径:新位置优先,不存在则回退旧 {@code .jcc/settings.json};
     * 两者都不存在时返回新位置(供调用方按需创建)。
     */
    public static Path projectSettingsForRead(Path cwd) {
        Path now = projectSettingsFile(cwd);
        if (Files.isRegularFile(now)) {
            return now;
        }
        Path legacy = legacyProjectSettingsFile(cwd);
        return Files.isRegularFile(legacy) ? legacy : now;
    }

    /** 全局设置的读取路径,口径同 {@link #projectSettingsForRead}。 */
    public static Path globalSettingsForRead() {
        Path now = globalSettingsFile();
        if (Files.isRegularFile(now)) {
            return now;
        }
        Path legacy = legacyGlobalSettingsFile();
        return Files.isRegularFile(legacy) ? legacy : now;
    }

    /**
     * 该项目是否仍在用旧布局(设置只在 {@code .jcc/} 里)。
     * 供 {@code /doctor} 提示"建议迁移到 .jclaudecode/",不在加载路径上主动搬迁。
     */
    public static boolean usesLegacyProjectLayout(Path cwd) {
        return !Files.isRegularFile(projectSettingsFile(cwd))
                && Files.isRegularFile(legacyProjectSettingsFile(cwd));
    }
}
