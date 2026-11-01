package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 项目层"会执行本机代码"的配置的信任台账(审查 round 488,round 489 泛化到 MCP)。
 *
 * <p><b>要解决什么</b>:有两类配置随仓库一起分发,而加载它们就等于<b>以当前用户身份
 * 执行仓库作者写的东西</b>:
 * <ul>
 *   <li>{@code <cwd>/.jclaudecode/settings.json} 的 {@code hooks} 段(shell 命令);</li>
 *   <li>{@code <cwd>/.mcp.json} 的 {@code mcpServers}(stdio 服务器 = 启动子进程)。</li>
 * </ul>
 * 于是"clone 一个不可信仓库 + 启动 jcc"= 中招。本台账是这两道门的共同依据。
 *
 * <p><b>台账形态</b>:{@code <JCC_HOME>/.jclaudecode/trust.json}
 * <pre>{@code {"hooks|<项目文件绝对路径>": "<指纹>", "mcp|<项目文件绝对路径>": "<指纹>"}}</pre>
 * key 带类别前缀:同一份文件里两类配置各自授权、互不牵连。
 *
 * <p><b>为什么记指纹而不是布尔值</b>:只记"信任过这个项目"的话,仓库后续一次
 * {@code git pull} 就能换掉内容而授权依然有效——等于没授权。指纹只覆盖被授权的
 * 那个子树(hooks 不含 permissions / system_append;mcp 只看 mcpServers),
 * 因此用户改无关配置不会让授权失效,改受管配置则必须重新确认。
 *
 * <p><b>为什么台账在全局目录</b>:若放在项目内,不可信仓库可以连授权文件一起提交,
 * 授权就形同虚设。
 */
public final class ProjectTrust {

    /**
     * 受管配置类别。
     *
     * @param subtreeKey 该类别在配置文件里的 JSON 键名(决定指纹覆盖范围)
     * @param label      面向用户的中文名,用于告警与命令输出
     */
    public enum Kind {
        /** {@code settings.json} 的 hooks 段。 */
        HOOKS("hooks", "hooks"),
        /** {@code .mcp.json} 的 mcpServers 段。 */
        MCP("mcpServers", "MCP 服务器"),
        /** {@code settings.json} 的 permissions 段(项目层 allow 的信任门,审查 P1-2)。 */
        PERMISSIONS("permissions", "项目 permissions");

        private final String subtreeKey;
        private final String label;

        Kind(String subtreeKey, String label) {
            this.subtreeKey = subtreeKey;
            this.label = label;
        }

        /** 该类别在配置文件里的 JSON 键名。 */
        public String subtreeKey() {
            return subtreeKey;
        }

        /** 面向用户的名称。 */
        public String label() {
            return label;
        }
    }

    /**
     * 项目层 MCP 配置文件名。
     *
     * <p>放在本类而不是 {@code McpConfig} 里,是为了让"受管配置的文件位置"只有一处定义:
     * 信任门、{@code /trust-mcp}、{@code doctor}、{@code McpConfig} 全部读它,
     * 避免"门看的路径"与"实际加载的路径"漂移(那正是这类安全门最容易失效的方式)。
     */
    public static final String MCP_FILE_NAME = ".mcp.json";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private ProjectTrust() {
    }

    /**
     * 该类别的项目配置文件位置。
     *
     * @param kind 受管类别
     * @param cwd  工作目录
     * @return 该类别实际读取的项目配置文件路径
     */
    public static Path configFileOf(Kind kind, Path cwd) {
        return switch (kind) {
            case HOOKS -> dev.jclaudecode.JccPaths.projectSettingsForRead(cwd);
            case MCP -> cwd.toAbsolutePath().normalize().resolve(MCP_FILE_NAME);
            case PERMISSIONS -> dev.jclaudecode.JccPaths.projectSettingsForRead(cwd);
        };
    }

    /**
     * 台账路径:{@code <JCC_HOME>/.jclaudecode/trust.json}。
     *
     * <p>系统属性 {@code jcc.trust.file} 可覆盖:一是给用户把台账搬到别处
     * (如 HOME 只读或多用户共享的机器),二是让测试能走<b>真实生产链路</b>
     * (AgentLoop → Hooks.load → 信任门)而不碰真实 HOME——只换台账位置,
     * 不绕过裁决本身。
     *
     * @return 生效的台账路径
     */
    public static Path trustFile() {
        String override = System.getProperty("jcc.trust.file");
        if (override != null && !override.isBlank()) {
            return Path.of(override.strip());
        }
        return dev.jclaudecode.JccPaths.globalTrustFile();
    }

    /**
     * 计算项目配置文件里某一受管类别子树的指纹。
     *
     * <p>只取该子树:改 permissions / system_append 不应让 hooks 授权失效,
     * 改 {@code .mcp.json} 里无关字段也不应让 MCP 授权失效。
     * 用 Jackson 解析后的节点序列化作为哈希输入——同一份文件内容序列化结果稳定,
     * 因此"改一个字节就换指纹"成立。
     *
     * @param kind   受管类别
     * @param file   项目配置文件(settings.json 或 .mcp.json)
     * @return sha256 十六进制;文件不存在、无该子树或解析失败时返回空串
     *         (空串语义为"没有需要授权的内容",调用方据此直接放行)
     */
    public static String fingerprintOf(Kind kind, Path file) {
        if (kind == null || file == null || !Files.isRegularFile(file)) {
            return "";
        }
        try {
            JsonNode root = MAPPER.readTree(Files.readString(file, StandardCharsets.UTF_8));
            JsonNode subtree = root == null ? null : root.path(kind.subtreeKey());
            if (subtree == null || !subtree.isObject() || subtree.isEmpty()) {
                return "";
            }
            return sha256Hex(subtree.toString());
        } catch (IOException | RuntimeException e) {
            // 读不动就当"没有可授权的内容":调用方据此跳过该层,
            // 而"跳过执行"永远比"猜着执行"安全
            return "";
        }
    }

    /**
     * 该指纹是否已在台账中登记(生产台账路径)。
     *
     * @param kind       受管类别
     * @param file       项目配置文件
     * @param fingerprint 当前指纹(来自 {@link #fingerprintOf})
     * @return true 表示已授权
     */
    public static boolean isTrusted(Kind kind, Path file, String fingerprint) {
        return isTrusted(kind, trustFile(), file, fingerprint);
    }

    /** 显式指定台账文件的判定(测试与 CLI/doctor 跨包使用)。 */
    public static boolean isTrusted(Kind kind, Path trustFile, Path file, String fingerprint) {
        if (fingerprint == null || fingerprint.isBlank()) {
            return true; // 没有该子树就没有要授权的东西
        }
        if (kind == null || file == null) {
            return false;
        }
        return fingerprint.equals(readLedger(trustFile).path(keyOf(kind, file)).asText(""));
    }

    /**
     * 把当前指纹登记进台账(生产台账路径)。
     *
     * @param kind       受管类别
     * @param file       项目配置文件
     * @param fingerprint 当前指纹
     * @throws IOException 台账写入失败
     */
    public static void trust(Kind kind, Path file, String fingerprint) throws IOException {
        trust(kind, trustFile(), file, fingerprint);
    }

    /** 显式指定台账文件的登记(测试与 CLI 跨包使用)。 */
    public static void trust(Kind kind, Path trustFile, Path file, String fingerprint) throws IOException {
        if (kind == null || file == null || fingerprint == null || fingerprint.isBlank()) {
            return;
        }
        ObjectNode ledger = readLedger(trustFile);
        ledger.put(keyOf(kind, file), fingerprint);
        Path parent = trustFile.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        // R541(P1-4)：台账同样走原子写。信任台账损坏本身是 fail-closed（全部未授权），
        // 但会把用户已有的授权一次抹掉；与 settings 同一口径，顺手复用 writeAtomically。
        SettingsManager.writeAtomically(trustFile,
                MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(ledger) + System.lineSeparator());
    }

    /**
     * 解析"是否强制信任项目层 hooks"的环境变量(纯函数,便于测试)。
     *
     * <p>给 headless / 脚本场景留的逃生口:非交互形态下没有 {@code /trust-hooks} 可用。
     * 只认明确的真值,拼错一律按"不信任"处理。
     *
     * @param raw {@code JCC_TRUST_PROJECT_HOOKS} 的原始取值
     * @return true 表示用户显式选择信任
     */
    public static boolean parseTrustFlag(String raw) {
        if (raw == null) {
            return false;
        }
        String v = raw.strip().toLowerCase(java.util.Locale.ROOT);
        return "1".equals(v) || "true".equals(v) || "yes".equals(v) || "on".equals(v);
    }

    /**
     * 台账的键:{@code <类别>|<文件绝对规范路径>}。
     *
     * <p>绝对规范路径避免相对路径写法差异造成重复条目;类别前缀让同一份文件里的
     * 两类配置各自授权、互不牵连。
     */
    private static String keyOf(Kind kind, Path file) {
        return kind.name().toLowerCase(java.util.Locale.ROOT) + "|" + file.toAbsolutePath().normalize();
    }

    /** 读台账;文件缺失/损坏时返回空对象(损坏即视为"全部未授权",不阻塞启动)。 */
    private static ObjectNode readLedger(Path trustFile) {
        if (trustFile == null || !Files.isRegularFile(trustFile)) {
            return MAPPER.createObjectNode();
        }
        try {
            JsonNode node = MAPPER.readTree(Files.readString(trustFile, StandardCharsets.UTF_8));
            if (node != null && node.isObject()) {
                return (ObjectNode) node;
            }
        } catch (IOException | RuntimeException e) {
            // 损坏的台账按空处理:最坏结果是重新确认一次,不会误放行
        }
        return MAPPER.createObjectNode();
    }

    private static String sha256Hex(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 是 JDK 必备算法,走到这里说明运行环境异常
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
