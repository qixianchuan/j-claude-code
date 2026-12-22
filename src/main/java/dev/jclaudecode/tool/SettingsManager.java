package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 权限设置文件管理(FR-23 / notes/13 §1):
 * - 分层:全局 `~/.jcc/settings.json` → 项目 `<cwd>/.jcc/settings.json`,列表合并、deny 优先;
 * - 格式(严格 JSON):
 *   {"permissions": {"allow": ["Bash(npm run lint)"], "deny": ["Read(./.env)"]}}
 * - "永久允许"(仅 Bash 命令)写入项目文件 permissions.allow(exact 规则);
 * - 破 JSON → 警告并跳过该层,不崩(NFR-4,notes/13 D7)。
 *
 * 设计取舍:
 * - 全是静态方法、无实例状态:设置文件读取是低频的一次性动作,没必要持有连接或缓存;
 * - 只允许"追加"不允许"删除":落盘路径只有 {@link #saveProjectAllow},且写入前复用
 *   已有的 JSON 结构,不会顺手清理用户手写的其它键;
 * - deny 优先是在 {@link PermissionGate} 的裁决顺序里体现的,加载期只做列表累加,
 *   保持本类纯粹。
 *
 * 协作:加载结果喂给 {@link PermissionGate} 构造;{@link #loadSystemAppend} 的结果
 * 进入系统提示词的 L1 追加层(ADR-011)。
 */
public final class SettingsManager {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private SettingsManager() {
    }

    /**
     * 合并后的权限规则。
     *
     * <p>两个 List 是可变的引用,仅为"加载期逐层堆积"服务 —— 用 {@code List} 而非
     * 不可变副本,是为了让 {@link #appendLayer} 能原地累加;加载完成后调用方
     * ({@link PermissionGate})会自己拷贝一份,不再共享本引用。
     *
     * @param allow 允许规则
     * @param deny  拒绝规则
     */
    public record PermissionSettings(List<String> allow, List<String> deny) {

        /** @return 两个空列表构成的空设置(非 null,便于调用方无条件 addAll) */
        public static PermissionSettings empty() {
            return new PermissionSettings(new ArrayList<>(), new ArrayList<>());
        }
    }

    /**
     * 系统提示词追加段(system_append,ADR-011 L1;与 permissions 分属两个 schema 键)。
     *
     * @param systemAppend 追加文本;未配置时为 null
     */
    public record PromptSettings(String systemAppend) {

        /** @return 无追加内容的实例 */
        public static PromptSettings none() {
            return new PromptSettings(null);
        }
    }

    /**
     * 单条 hook 规则(notes/370,阶段十 G54)。
     *
     * @param matcher 工具名匹配的正则({@code matches()} 全串匹配);空白 = 匹配全部
     * @param command hook 命令(经平台 shell 执行,cwd 为项目根;事件 JSON 从 stdin 注入)
     */
    public record HookRule(String matcher, String command) {
    }

    /**
     * 合并后的 hooks 配置(全局+项目两层,先全局后项目)。
     *
     * @param preToolUse  工具执行前触发;exit 2 可阻断
     * @param postToolUse 工具执行后触发(无论成败)
     * @param stop            一轮对话结束时触发
     * @param userPromptSubmit 用户输入进入模型前触发(notes/382,阶段十一 G70):
     *                         exit 2 拒绝本次输入,stdout 作为附加上下文;
     *                         没有"哪个工具"可匹配,故不参与 matcher,所有规则都执行
     */
    public record HooksSettings(List<HookRule> preToolUse, List<HookRule> postToolUse, List<HookRule> stop,
                                List<HookRule> userPromptSubmit,
                                List<HookRule> preCompact, List<HookRule> sessionStart) {

        /**
         * 三事件构造(notes/382 前既有形态)。保留它不是为了兼容旧代码,
         * 而是承认"只想配前三个事件"是常见写法——让调用方不必为第四个事件
         * 写一串 {@code new ArrayList<>()} 噪声。{@code userPromptSubmit} 默认为空。
         */
        public HooksSettings(List<HookRule> preToolUse, List<HookRule> postToolUse, List<HookRule> stop) {
            this(preToolUse, postToolUse, stop, new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        }

        /** R471 兼容:四事件便捷构造(UPS 之后的两个新事件默认空)——既有调用方零改动。 */
        public HooksSettings(List<HookRule> preToolUse, List<HookRule> postToolUse, List<HookRule> stop,
                             List<HookRule> userPromptSubmit) {
            this(preToolUse, postToolUse, stop, userPromptSubmit, new ArrayList<>(), new ArrayList<>());
        }

        /** @return 四组空列表构成的空设置(非 null,便于调用方无条件使用) */
        public static HooksSettings empty() {
            return new HooksSettings(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(),
                    new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        }
    }

    /**
     * 全局设置文件的<b>写入</b>位置(notes/379):{@code <JCC_HOME|user.home>/.jclaudecode/settings.json}。
     * 旧位置 {@code .jcc/settings.json} 仍兼容读,见 {@link dev.jclaudecode.JccPaths#globalSettingsForRead()}。
     */
    public static Path globalSettingsFile() {
        return dev.jclaudecode.JccPaths.globalSettingsFile();
    }

    /**
     * 项目设置文件的<b>写入</b>位置(notes/379):{@code <cwd>/.jclaudecode/settings.json}。
     * 旧位置 {@code <cwd>/.jcc/settings.json} 仍兼容读(双读单写,不搬用户数据)。
     *
     * @param cwd 工作目录
     */
    public static Path projectSettingsFile(Path cwd) {
        return dev.jclaudecode.JccPaths.projectSettingsFile(cwd);
    }

    /**
     * 加载并合并 全局 → 项目 两层权限设置(列表累加;破 JSON 只警告跳过该层,不抛异常)。
     *
     * @param cwd 工作目录
     * @return 合并后的规则;文件缺失时为空规则集(绝不是 null)
     */
    public static PermissionSettings load(Path cwd) {
        return load(dev.jclaudecode.JccPaths.globalSettingsForRead(),
                dev.jclaudecode.JccPaths.projectSettingsForRead(cwd),
                ProjectTrust.trustFile(),
                ProjectTrust.parseTrustFlag(System.getenv("JCC_TRUST_PROJECT_HOOKS")));
    }

    /**
     * 加载 system_append(ADR-011 L1):项目层优先,项目层缺失才回退全局层
     * (项目内的约定应当能盖过个人全局习惯)。
     * 破 JSON 或无该键 → 内容为 null(不崩,NFR-4)。
     *
     * @param cwd 工作目录
     * @return 提示词设置;{@code systemAppend()} 为 null 表示没有追加
     */
    public static PromptSettings loadSystemAppend(Path cwd) {
        String global = readAppend(dev.jclaudecode.JccPaths.globalSettingsForRead(), "全局设置");
        Path projectFile = dev.jclaudecode.JccPaths.projectSettingsForRead(cwd);
        String project = readAppend(projectFile, "项目设置");
        if (project != null && !ProjectTrust.isPromptTextTrusted(projectFile, project)) {
            // 第 67 批：项目层 systemAppend 属于提示词注入面，未信任时跳过并回退全局层
            project = null;
        }
        return new PromptSettings(project != null ? project : global);
    }

    /**
     * 读取项目 settings 的 systemAppend 原文（不校验信任），供 /trust-prompts 预览与确认登记。
     *
     * @param cwd 工作目录
     * @return 项目层追加文本；缺失/为空/解析失败返回 null
     */
    public static String projectSystemAppendRaw(Path cwd) {
        return readAppend(dev.jclaudecode.JccPaths.projectSettingsForRead(cwd), "项目设置");
    }

    /**
     * 加载并合并 两层 hooks 配置(notes/370,阶段十 G54):列表累加,先全局后项目——
     * 两层都会执行(与 permissions 的"合并去重"不同,hooks 是动作不是裁决,重复配置
     * 意味着用户想要两次执行)。
     *
     * @param cwd 工作目录
     * @return 合并后的 hooks;文件缺失时为空配置(绝不是 null)
     */
    public static HooksSettings loadHooks(Path cwd) {
        // 审查 round 488:项目层 hooks 随仓库分发,未经确认不得执行(供应链 RCE 面)
        return loadHooks(cwd, System.getenv());
    }

    /**
     * 带注入环境变量表的版本(第 17 批 §5.5):信任逃生口 {@code JCC_TRUST_PROJECT_HOOKS}
     * 从 {@code env} 读,供 {@code /doctor} 用同一份环境快照完成加载与信任裁决,测试也可
     * 直接注入 Map 而不改进程环境(此前 Doctor 直读 {@code System.getenv()},破坏可测口径)。
     *
     * @param cwd 工作目录
     * @param env 环境变量表;{@code null} 按"未设置"处理
     * @return 合并后的 hooks;文件缺失时为空配置(绝不是 null)
     */
    public static HooksSettings loadHooks(Path cwd, java.util.Map<String, String> env) {
        return loadHooks(dev.jclaudecode.JccPaths.globalSettingsForRead(),
                dev.jclaudecode.JccPaths.projectSettingsForRead(cwd),
                ProjectTrust.trustFile(),
                ProjectTrust.parseTrustFlag(env == null ? null : env.get("JCC_TRUST_PROJECT_HOOKS")));
    }

    /**
     * 显式指定两个文件的 hooks 加载(测试接缝,不动真实的 ~/.jcc)。
     *
     * <p>等价于"项目层已信任"——只关心两层合并语义的用例不受信任门影响;
     * 需要覆盖信任裁决本身的用例请用四参重载。
     *
     * @param globalFile  全局设置文件
     * @param projectFile 项目设置文件
     * @return 合并后的 hooks
     */
    static HooksSettings loadHooks(Path globalFile, Path projectFile) {
        return loadHooks(globalFile, projectFile, null, true);
    }

    /**
     * 带信任裁决的加载(审查 round 488)。
     *
     * <p>项目层 hooks 只有在"该文件 hooks 段指纹已登记进信任台账"或显式
     * {@code forceTrust}({@code JCC_TRUST_PROJECT_HOOKS=1})时才合并;否则整层跳过
     * 并打可操作警告。全局层永远生效——它是用户自己机器上的文件,不存在"clone 即中招"。
     *
     * @param globalFile  全局设置文件(始终合并)
     * @param projectFile 项目设置文件(需信任裁决)
     * @param trustFile   信任台账(测试注入用;null 时按"空台账"处理)
     * @param forceTrust  是否显式信任(env 逃生口)
     * @return 合并后的 hooks(项目层被拒时只含全局层)
     */
    static HooksSettings loadHooks(Path globalFile, Path projectFile, Path trustFile, boolean forceTrust) {
        if (!projectHooksAllowed(projectFile, trustFile, forceTrust)) {
            String fingerprint = ProjectTrust.fingerprintOf(ProjectTrust.Kind.HOOKS, projectFile);
            System.err.println("[警告] 项目层 hooks 未信任,已跳过: " + projectFile);
            System.err.println("[警告] 该项目声明了 hooks(指纹 " + shortFingerprint(fingerprint)
                    + "),但不在信任台账里 —— 拒绝执行随仓库分发的命令。");
            System.err.println("[警告] 确认可信后执行 /trust-hooks 授权(或非交互场景设"
                    + " JCC_TRUST_PROJECT_HOOKS=1)。");
            projectFile = null;
        }
        HooksSettings merged = HooksSettings.empty();
        appendHookLayer(merged, readHooksFile(globalFile, "全局设置"));
        if (projectFile != null) {
            appendHookLayer(merged, readHooksFile(projectFile, "项目设置"));
        }
        return merged;
    }

    /**
     * 项目层 hooks 是否放行(审查 round 488)。
     *
     * <p>三种放行情形:① 该文件没有 hooks 段(空指纹,没有要授权的东西);
     * ② 显式 forceTrust;③ 指纹与信任台账里登记的一致(改过 hooks 段则指纹变化,重新确认)。
     *
     * @param projectFile 项目设置文件
     * @param trustFile   信任台账
     * @param forceTrust  是否显式信任
     * @return true 表示可执行项目层 hooks
     */
    public static boolean projectHooksAllowed(Path projectFile, Path trustFile, boolean forceTrust) {
        String fingerprint = ProjectTrust.fingerprintOf(ProjectTrust.Kind.HOOKS, projectFile);
        if (fingerprint.isBlank()) {
            return true;
        }
        if (forceTrust) {
            return true;
        }
        return ProjectTrust.isTrusted(ProjectTrust.Kind.HOOKS, trustFile, projectFile, fingerprint);
    }

    /**
     * 项目层 permissions 是否放行(审查 P1-2)。
     *
     * <p>语义与 {@link #projectHooksAllowed} 同口径:该文件 permissions 段无内容(空指纹) →
     * 放行(没有要授权的 allow);显式 forceTrust → 放行;指纹与台账登记一致 → 放行。
     * 未放行时调用方只忽略项目层 allow,deny 仍生效(保守方向)。
     *
     * @param projectFile 项目设置文件
     * @param trustFile   信任台账
     * @param forceTrust  是否显式信任
     * @return true 表示可采纳项目层 allow
     */
    public static boolean projectPermissionsAllowed(Path projectFile, Path trustFile, boolean forceTrust) {
        String fingerprint = ProjectTrust.fingerprintOf(ProjectTrust.Kind.PERMISSIONS, projectFile);
        if (fingerprint.isBlank()) {
            return true;
        }
        if (forceTrust) {
            return true;
        }
        return ProjectTrust.isTrusted(ProjectTrust.Kind.PERMISSIONS, trustFile, projectFile, fingerprint);
    }

    /** 指纹前 8 位(警告文案用;完整指纹太长,截断仍足以人工比对)。 */
    private static String shortFingerprint(String fingerprint) {
        return fingerprint.length() <= 8 ? fingerprint : fingerprint.substring(0, 8);
    }

    /** 把一层的 hooks 累加到合并结果上(R451 修复漏搬;R471 起六事件全量合并)。 */
    private static void appendHookLayer(HooksSettings merged, HooksSettings layer) {
        merged.preToolUse().addAll(layer.preToolUse());
        merged.postToolUse().addAll(layer.postToolUse());
        merged.stop().addAll(layer.stop());
        merged.userPromptSubmit().addAll(layer.userPromptSubmit());
        merged.preCompact().addAll(layer.preCompact());
        merged.sessionStart().addAll(layer.sessionStart());
    }

    /**
     * 读取单层设置文件的 hooks 段;任何异常都降级为"这一层不存在",只打警告。
     *
     * <p>schema:{@code {"hooks":{"PreToolUse":[{"matcher":"Bash","command":"..."}]}}};
     * 事件键名按 Claude Code 口径(帕斯卡),command 缺失/空白的规则跳过——
     * 一条不能执行的规则比没有规则更误导。
     *
     * @param file  设置文件
     * @param label 层名,用于警告文案
     * @return 该层的 hooks;文件不存在或解析失败时为空配置
     */
    private static HooksSettings readHooksFile(Path file, String label) {
        HooksSettings result = HooksSettings.empty();
        if (!Files.isRegularFile(file)) {
            return result;
        }
        try {
            JsonNode root = MAPPER.readTree(Files.readString(file, StandardCharsets.UTF_8));
            warnUnknownTopLevelKeys(root, label);
            JsonNode hooks = root.path("hooks");
            readHookRules(hooks.path("PreToolUse"), "PreToolUse", result.preToolUse());
            readHookRules(hooks.path("PostToolUse"), "PostToolUse", result.postToolUse());
            readHookRules(hooks.path("Stop"), "Stop", result.stop());
            readHookRules(hooks.path("UserPromptSubmit"), "UserPromptSubmit", result.userPromptSubmit());
            readHookRules(hooks.path("PreCompact"), "PreCompact", result.preCompact());
            readHookRules(hooks.path("SessionStart"), "SessionStart", result.sessionStart());
        } catch (IOException e) {
            System.err.println("[警告] " + label + "解析失败,已跳过该层: " + file + " (" + e.getMessage() + ")");
        }
        return result;
    }

    /** 只收带非空 command 的对象规则;matcher 缺失/空白视为匹配全部。R451:类型错误不再静默。 */
    private static void readHookRules(JsonNode node, String keyName, List<HookRule> target) {
        if (node.isMissingNode() || node.isNull()) {
            return;
        }
        if (!node.isArray()) {
            System.err.println("[警告] settings hooks 的 " + keyName + " 应为数组,实际是 "
                    + node.getNodeType() + ",整段被忽略(钩子未生效)");
            return;
        }
        for (JsonNode rule : node) {
            if (rule.isObject()) {
                String command = rule.path("command").asText("");
                if (command.isBlank()) {
                    System.err.println("[警告] settings hooks 的 " + keyName
                            + " 存在缺 command 的规则,该条被跳过(一条不能执行的规则比没有更误导)");
                    continue;
                }
                String matcher = rule.path("matcher").asText("");
                target.add(new HookRule(matcher, command));
            } else if (!rule.isNull()) {
                System.err.println("[警告] settings hooks 的 " + keyName + " 存在非对象规则("
                        + rule.getNodeType() + "),该条被跳过");
            }
        }
    }

    /**
     * 读取单层设置里的 system_append。
     *
     * @param file  设置文件
     * @param label 用于警告文案的层名("全局设置"/"项目设置")
     * @return 追加文本;文件不存在、解析失败、键缺失或为空白时返回 null
     */
    private static String readAppend(Path file, String label) {
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            JsonNode root = MAPPER.readTree(Files.readString(file, StandardCharsets.UTF_8));
            warnUnknownTopLevelKeys(root, label);
            // 兼容两种键名(notes/187 D2):/init 模板与 R148 示例用 systemAppend(camelCase),
            // 早期蛇形 system_append 也接受;project 层 camelCase 优先
            JsonNode append = root.path("systemAppend");
            if (!append.isTextual()) {
                append = root.path("system_append");
            }
            return append.isTextual() && !append.asText().isBlank() ? append.asText() : null;
        } catch (IOException e) {
            System.err.println("[警告] " + label + "解析失败,已跳过该层: " + file + " (" + e.getMessage() + ")");
            return null;
        }
    }

    /**
     * 显式指定两个文件的加载(测试用,便于构造临时目录而不动真实的 ~/.jcc)。
     *
     * @param globalFile  全局设置文件
     * @param projectFile 项目设置文件
     * @return 合并后的规则
     */
    static PermissionSettings load(Path globalFile, Path projectFile) {
        // 审查 P1-2:测试缝默认"项目层已信任" —— 只关心两层合并语义的用例不受信任门影响,
        // 口径与 loadHooks 的双参重载一致;需覆盖信任裁决的用例走四参重载。
        return load(globalFile, projectFile, null, true);
    }

    /**
     * 带信任裁决的四参加载(审查 P1-2)。全局层 allow/deny 永远生效;项目层 deny 永远生效,
     * 但项目层 allow 需过项目信任门 —— 否则 clone 不可信仓库里 permissions.allow 写的
     * Bash(<任意>) 宽规则会静默扩大模型自动执行面,而同一文件的 hooks 段已走 ProjectTrust 门,
     * 两边防线不能不对称(供应链 P1-2)。
     *
     * @param globalFile  全局设置文件(始终合并)
     * @param projectFile 项目设置文件(allow 需信任裁决,deny 恒生效)
     * @param trustFile   信任台账(测试注入用;null 时按"空台账"处理)
     * @param forceTrust  是否显式信任(env 逃生口)
     * @return 合并后的规则(项目层 allow 未信任时被忽略,deny 仍生效)
     */
    static PermissionSettings load(Path globalFile, Path projectFile, Path trustFile, boolean forceTrust) {
        PermissionSettings merged = PermissionSettings.empty();
        appendLayer(merged, readFile(globalFile, "全局设置"));
        // 项目层 deny 先并入:deny 是保守方向,永远生效(与被信任与否无关)
        PermissionSettings project = readFile(projectFile, "项目设置");
        merged.deny().addAll(project.deny());
        if (projectPermissionsAllowed(projectFile, trustFile, forceTrust)) {
            merged.allow().addAll(project.allow());
        } else if (!project.allow().isEmpty()) {
            System.err.println("[警告] 项目层 permissions.allow 未被信任,该文件 allow 规则被忽略"
                    + "(deny 不受影响,仍生效): " + projectFile);
            System.err.println("[警告] 忽略项目层 allow 是保守方向 —— 宁可多问一次,也不让随仓库分发的"
                    + "规则扩大自动执行面(非交互场景可设 JCC_TRUST_PROJECT_HOOKS=1)");
        }
        return merged;
    }

    /**
     * 写入前的基线对象(审查批次 1 严重 1 修复)。
     *
     * <p>notes/379 §3 的取舍是"双读单写":<b>写永远落新位置</b>,旧文件只读不回写。
     * 该原则要保住的两条是"老用户不丢东西"与"不污染旧路径"。原实现只满足了后者 ——
     * 写新位置时若文件不存在就<b>凭空建一个只含本次改动的空壳</b>,而
     * {@link dev.jclaudecode.JccPaths#projectSettingsForRead} 是新位置优先,于是新壳
     * 立刻遮蔽旧文件,旧文件里的 {@code deny}/{@code hooks}/{@code systemAppend} 静默失效。
     * 触发门槛极低:旧布局项目只要点一次"永久允许"或切一次主题配色,拒绝规则就没了。
     *
     * <p>本方法按"新优先、新缺则旧"取基线,写出的新文件因此是旧内容的超集 ——
     * 既不丢东西,也不回写旧路径,迁移还顺带完成了。
     *
     * @param cwd 工作目录
     * @return 可安全修改的 ObjectNode(不会是 null)
     */
    public static ObjectNode projectSettingsForWrite(Path cwd) {
        Path seed = dev.jclaudecode.JccPaths.projectSettingsForRead(cwd);
        ObjectNode fresh = MAPPER.createObjectNode();
        if (!Files.isRegularFile(seed)) {
            return fresh;
        }
        try {
            JsonNode existing = MAPPER.readTree(Files.readString(seed, StandardCharsets.UTF_8));
            if (existing != null && existing.isObject()) {
                return (ObjectNode) existing;
            }
        } catch (IOException e) {
            System.err.println("[警告] 项目设置文件损坏,已重建: " + seed);
        }
        return fresh;
    }

    /**
     * 把一条 allow 规则永久写入项目设置文件(仅 Bash 命令使用,notes/13 D2)。
     *
     * <p>不变量:已存在的同文规则直接返回(幂等,不会把 allow 越点越长);
     * 复用文件里已有的 JSON 结构,只在 {@code permissions.allow} 上追加,
     * 用户手写的其它键原样保留。原文件损坏时重建一个新对象 —— 只丢损坏的设置,
     * 不影响其它文件。段<b>类型写坏</b>(如 {@code permissions} 是字符串、{@code allow}
     * 是对象)时按既有语义<b>替换该段</b>继续写入(R501:恢复 withObject 之前的口径,
     * 不得抛异常 —— 调用点只兜 IOException,未检查异常会让"永久允许"直接炸会话)。
     *
     * @param cwd  工作目录
     * @param rule 要持久化的规则串(通常是 {@code Bash(<命令>)} 精确形态)
     * @throws IOException 创建目录或写文件失败
     */
    public static void saveProjectAllow(Path cwd, String rule) throws IOException {
        // R541(P1-3)：读-改-写必须在锁内。此前 8 个线程并发调本方法只留 1 条（实测），
        // 用户显式点的"永久允许"静默蒸发。丢更新方向虽保守（少 allow），仍属正确性缺陷。
        // 跨进程（同项目开两个 jcc）的残余风险：唯一临时名 + ATOMIC_MOVE 已保证不会产生
        // 半截文件（那会让整个 deny 层 fail-open），极端并发下仍可能少一条，下次确认即可补回。
        synchronized (PROJECT_WRITE_LOCK) {
            saveProjectAllowLocked(cwd, rule);
        }
    }

    /** 信任台账文件锁对象（同进程内串行化项目 settings 读-改-写）。 */
    private static final Object PROJECT_WRITE_LOCK = new Object();

    private static void saveProjectAllowLocked(Path cwd, String rule) throws IOException {
        Path file = projectSettingsFile(cwd);
        ObjectNode root = projectSettingsForWrite(cwd);
        // R501 修复(R494-499 复盘):这里必须是"存在且类型对就用,否则**替换该段**"的
        // 原有语义。不能用 withObject/withArray——Jackson 2.17 实测(探针)对"存在但非
        // 对象/数组"的现值抛 UnsupportedOperationException(默认 OverwriteMode.NULLS),
        // 而旧实现是静默替换;行为漂移会让"settings.json 的 permissions 段被写坏"
        // (手改/别的工具写入)的用户在选永久允许(p)时整个会话崩掉 —— 调用点
        // approveWithMemory 只 catch IOException,未检查异常直接穿透。
        // instanceof 模式匹配同样无强转,-Xlint:all 下零告警。
        JsonNode existingPerms = root.get("permissions");
        ObjectNode perms = existingPerms instanceof ObjectNode o ? o : root.putObject("permissions");
        JsonNode existingAllow = perms.get("allow");
        ArrayNode allow = existingAllow instanceof ArrayNode a ? a : perms.putArray("allow");
        for (JsonNode node : allow) {
            if (node.isTextual() && node.asText().equals(rule)) {
                return; // 已存在,去重
            }
        }
        allow.add(rule);
        Files.createDirectories(file.getParent());
        String pretty = MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(root);
        // R508(审查 §3.4):改原子写。直接 TRUNCATE_EXISTING 若中途崩溃/断电会留下截断的 JSON,
        // 而 readFile 解析失败会降级成"空层" —— 用户的 deny 规则就此静默消失(fail-open)。
        writeAtomically(file, pretty + System.lineSeparator());
        // 审查 P1-2:永久允许即用户显式授权了该项目层 permissions 段 —— 写完后把当前指纹登记进
        // 信任台账,否则项目层 allow 会在下次启动被信任门拦下,"永久允许"名存实亡。登记失败不上抛:
        // 主写已完成,最多下次多确认一次(调用点只兜 IOException)。
        try {
            ProjectTrust.trust(ProjectTrust.Kind.PERMISSIONS, file,
                    ProjectTrust.fingerprintOf(ProjectTrust.Kind.PERMISSIONS, file));
        } catch (IOException e) {
            System.err.println("[警告] 登记项目层 permissions 信任失败(下次启动该 allow 可能需重新确认): "
                    + e.getMessage());
        }
    }

    /**
     * 原子写文本文件:先写同目录临时文件,再 {@code ATOMIC_MOVE} 覆盖(审查 §3.4,round 508)。
     *
     * <p>临时文件与目标<b>同目录</b>,保证 {@code ATOMIC_MOVE} 不跨卷;个别文件系统不支持时
     * 退化为普通替换(仍比原地截断安全 —— 目标要么是旧内容、要么是新内容,不会是半截)。
     *
     * <p>R541(P1-3)：临时名改为 {@link PathSafety#uniqueTempSibling}（pid+nanoTime 唯一）。
     * 固定 {@code <目标>.tmp} 是 R523 在 WriteTool/EditTool 上修过的同一个坑（见 WriteTool 注释）：
     * 同项目跨进程（REPL + {@code jcc -p}）共用一个固定临时名时，A 的 ATOMIC_MOVE 可能把
     * B 正在写的半截临时文件移成正式文件 → 解析失败 → 该层规则（含 deny）全部失效。
     * 现提为 public 供 {@code Cli.persistTheme} 与 {@code ProjectTrust.trust} 复用（P1-4）。
     */
    public static void writeAtomically(Path file, String content) throws IOException {
        // R542(P2-6)：委托 PathSafety.atomicReplace（纪律唯一出口）。
        // 本方法保留是为了已有调用点与测试不用改 import，行为逐字等价。
        PathSafety.atomicReplace(file, content);
    }

    /** 把一层的规则累加到合并结果上;顺序敏感(先全局后项目,deny 优先在裁决侧实现)。 */
    private static void appendLayer(PermissionSettings merged, PermissionSettings layer) {
        merged.allow().addAll(layer.allow());
        merged.deny().addAll(layer.deny());
    }

    /**
     * 读取单层设置文件的 permissions 段;任何异常都降级为"这一层不存在",只打警告。
     *
     * @param file  设置文件
     * @param label 层名,用于警告文案
     * @return 该层的规则;文件不存在或解析失败时为空规则集
     */
    private static PermissionSettings readFile(Path file, String label) {
        PermissionSettings result = PermissionSettings.empty();
        if (!Files.isRegularFile(file)) {
            return result;
        }
        try {
            JsonNode root = MAPPER.readTree(Files.readString(file, StandardCharsets.UTF_8));
            warnUnknownTopLevelKeys(root, label);
            JsonNode permissions = root.path("permissions");
            readRules(permissions.path("allow"), "permissions.allow", result.allow());
            readRules(permissions.path("deny"), "permissions.deny", result.deny());
        } catch (IOException e) {
            // R508(审查 §3.4):解析失败意味着这一层的 allow **与 deny** 都不生效 —— 必须把
            // "deny 已失效"说清楚,否则用户会以为写坏的文件只是"没配规则",实则失去了防护
            // (fail-open)。原子写(见 writeAtomically)已让这种情况很难再发生。
            System.err.println("[警告] " + label + "解析失败,该层规则(含 deny)全部未生效: "
                    + file + " (" + e.getMessage() + ");请修复或删除该文件");
        }
        return result;
    }

    /**
     * 只收文本且非空白的规则:JSON 里出现 null / 对象 / 空串不应变成一条永远匹配不了的规则。
     * R451:类型错误不再静默——{@code deny} 写成字符串、数组里混入对象等都会打 stderr 警告
     * ("规则悄悄不生效"比报错更坑,用户会以为是自己用法错了)。
     */
    private static void readRules(JsonNode node, String keyName, List<String> target) {
        if (node.isMissingNode() || node.isNull()) {
            return;
        }
        if (!node.isArray()) {
            System.err.println("[警告] settings 的 " + keyName + " 应为数组,实际是 "
                    + node.getNodeType() + ",整段被忽略(规则未生效)");
            return;
        }
        for (JsonNode rule : node) {
            if (rule.isTextual() && !rule.asText().isBlank()) {
                target.add(rule.asText());
            } else if (!rule.isNull()) {
                System.err.println("[警告] settings 的 " + keyName + " 第 "
                        + target.size() + " 条之后存在非文本规则("
                        + rule.getNodeType() + "),该条被跳过");
            }
        }
    }

    /**
     * R451:扫描顶层未知键并警告。已知键之外(下划线开头的注释键除外)一律提示,
     * 防止"写错键名被静默忽略"——权限/钩子配置拼错一个字母等于没配。
     */
    private static void warnUnknownTopLevelKeys(JsonNode root, String label) {
        if (root == null || !root.isObject()) {
            return;
        }
        var fields = root.fieldNames();
        while (fields.hasNext()) {
            String name = fields.next();
            if (name.startsWith("_")) {
                continue;
            }
            switch (name) {
                case "permissions", "systemAppend", "system_append", "hooks", "theme" -> { }
                default -> System.err.println("[警告] " + label + "存在未知顶层键 \"" + name
                        + "\"(已知: permissions/systemAppend/hooks/theme;下划线开头视为注释)");
            }
        }
    }
}
