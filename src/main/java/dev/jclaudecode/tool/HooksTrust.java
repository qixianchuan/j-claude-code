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
 * 项目层 hooks 的信任台账(审查 round 488)。
 *
 * <p><b>要解决什么</b>:hooks 配置在 {@code <cwd>/.jclaudecode/settings.json} 里,
 * 而该文件随仓库一起分发。此前 {@code Hooks.load} 会无条件合并并执行项目层命令 ——
 * 于是"clone 一个不可信仓库 + 启动 jcc"就等于"以当前用户身份执行仓库作者写的任意命令"。
 * 这与 MCP 的 {@code .mcp.json} 是同一类供应链信任问题,且 hooks 更隐蔽
 * (文件名不像 {@code .mcp.json} 那样一眼可疑)。
 *
 * <p><b>台账形态</b>:{@code <JCC_HOME>/.jclaudecode/trust.json}
 * <pre>{@code {"<项目设置文件绝对路径>": "<hooks 段指纹>"}}</pre>
 *
 * <p><b>为什么记指纹而不是布尔值</b>:只记"信任过这个项目"的话,仓库后续一次
 * {@code git pull} 就能换掉 hooks 内容而授权依然有效——等于没授权。指纹只覆盖
 * {@code hooks} 子树(不含 permissions / system_append),因此用户改无关配置不会
 * 让授权失效,改 hooks 则必须重新确认。
 *
 * <p><b>为什么台账在全局目录</b>:若放在项目内,不可信仓库可以连授权文件一起提交,
 * 授权就形同虚设。
 */
public final class HooksTrust {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private HooksTrust() {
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
     * 计算项目设置文件里 {@code hooks} 段的指纹。
     *
     * <p>只取 {@code hooks} 子树:改 permissions / system_append 不应让 hooks 授权失效。
     * 用 Jackson 解析后的节点序列化作为哈希输入——同一份文件内容序列化结果稳定,
     * 因此"改一个字节就换指纹"成立。
     *
     * @param projectSettingsFile 项目设置文件
     * @return sha256 十六进制;文件不存在、无 hooks 段或解析失败时返回空串
     *         (空串语义为"没有需要授权的 hooks",调用方据此直接放行)
     */
    public static String fingerprintOf(Path projectSettingsFile) {
        if (projectSettingsFile == null || !Files.isRegularFile(projectSettingsFile)) {
            return "";
        }
        try {
            JsonNode root = MAPPER.readTree(Files.readString(projectSettingsFile, StandardCharsets.UTF_8));
            JsonNode hooks = root == null ? null : root.path("hooks");
            if (hooks == null || !hooks.isObject() || hooks.isEmpty()) {
                return "";
            }
            return sha256Hex(hooks.toString());
        } catch (IOException | RuntimeException e) {
            // 读不动就当"没有可授权的 hooks":调用方据此跳过项目层 hooks,
            // 而"跳过执行"永远比"猜着执行"安全
            return "";
        }
    }

    /**
     * 该指纹是否已在台账中登记(生产台账路径)。
     *
     * @param projectSettingsFile 项目设置文件
     * @param fingerprint         当前 hooks 段指纹(来自 {@link #fingerprintOf})
     * @return true 表示已授权
     */
    public static boolean isTrusted(Path projectSettingsFile, String fingerprint) {
        return isTrusted(trustFile(), projectSettingsFile, fingerprint);
    }

    /** 显式指定台账文件的判定(测试与 CLI/doctor 跨包使用)。 */
    public static boolean isTrusted(Path trustFile, Path projectSettingsFile, String fingerprint) {
        if (fingerprint == null || fingerprint.isBlank()) {
            return true; // 没有 hooks 段就没有要授权的东西
        }
        if (projectSettingsFile == null) {
            return false;
        }
        String key = keyOf(projectSettingsFile);
        return fingerprint.equals(readLedger(trustFile).path(key).asText(""));
    }

    /**
     * 把当前指纹登记进台账(生产台账路径)。
     *
     * @param projectSettingsFile 项目设置文件
     * @param fingerprint         当前 hooks 段指纹
     * @throws IOException 台账写入失败
     */
    public static void trust(Path projectSettingsFile, String fingerprint) throws IOException {
        trust(trustFile(), projectSettingsFile, fingerprint);
    }

    /** 显式指定台账文件的登记(测试与 CLI 跨包使用)。 */
    public static void trust(Path trustFile, Path projectSettingsFile, String fingerprint) throws IOException {
        if (projectSettingsFile == null || fingerprint == null || fingerprint.isBlank()) {
            return;
        }
        ObjectNode ledger = readLedger(trustFile);
        ledger.put(keyOf(projectSettingsFile), fingerprint);
        Path parent = trustFile.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        MAPPER.writerWithDefaultPrettyPrinter().writeValue(trustFile.toFile(), ledger);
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

    /** 台账的键:项目设置文件的绝对规范路径(避免相对路径写法差异造成重复条目)。 */
    private static String keyOf(Path projectSettingsFile) {
        return projectSettingsFile.toAbsolutePath().normalize().toString();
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
