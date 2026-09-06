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
 */
public final class SettingsManager {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private SettingsManager() {
    }

    /** 合并后的权限规则(承载引用可变,仅为加载期堆积)。 */
    public record PermissionSettings(List<String> allow, List<String> deny) {

        public static PermissionSettings empty() {
            return new PermissionSettings(new ArrayList<>(), new ArrayList<>());
        }
    }

    /** 合并后的系统提示词追加(system_append,ADR-011 L1;规则与 append 分属两个 schema 键)。 */
    public record PromptSettings(String systemAppend) {

        public static PromptSettings none() {
            return new PromptSettings(null);
        }
    }

    public static Path globalSettingsFile() {
        return Path.of(System.getProperty("user.home"), ".jcc", "settings.json");
    }

    public static Path projectSettingsFile(Path cwd) {
        return cwd.toAbsolutePath().normalize().resolve(".jcc").resolve("settings.json");
    }

    /** 加载并合并 全局 → 项目 两层权限设置(列表累加;破 JSON 警告跳过该层)。 */
    public static PermissionSettings load(Path cwd) {
        return load(globalSettingsFile(), projectSettingsFile(cwd));
    }

    /**
     * 加载 system_append(ADR-011 L1):项目层优先,缺失回退全局层。
     * 破 JSON/无该键 → null(不崩,NFR-4)。
     */
    public static PromptSettings loadSystemAppend(Path cwd) {
        String global = readAppend(globalSettingsFile(), "全局设置");
        String project = readAppend(projectSettingsFile(cwd), "项目设置");
        return new PromptSettings(project != null ? project : global);
    }

    private static String readAppend(Path file, String label) {
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            JsonNode root = MAPPER.readTree(Files.readString(file, StandardCharsets.UTF_8));
            JsonNode append = root.path("system_append");
            return append.isTextual() && !append.asText().isBlank() ? append.asText() : null;
        } catch (IOException e) {
            System.err.println("[警告] " + label + "解析失败,已跳过该层: " + file + " (" + e.getMessage() + ")");
            return null;
        }
    }

    /** 显式两文件的加载(测试用)。 */
    static PermissionSettings load(Path globalFile, Path projectFile) {
        PermissionSettings merged = PermissionSettings.empty();
        appendLayer(merged, readFile(globalFile, "全局设置"));
        appendLayer(merged, readFile(projectFile, "项目设置"));
        return merged;
    }

    /** 把一条 allow 规则永久写入项目设置文件(仅 Bash 命令使用,notes/13 D2)。 */
    public static void saveProjectAllow(Path cwd, String rule) throws IOException {
        Path file = projectSettingsFile(cwd);
        ObjectNode root = MAPPER.createObjectNode();
        if (Files.isRegularFile(file)) {
            try {
                JsonNode existing = MAPPER.readTree(Files.readString(file, StandardCharsets.UTF_8));
                if (existing.isObject()) {
                    root = (ObjectNode) existing;
                }
            } catch (IOException e) {
                // 原文件损坏:重建(不覆盖用户其它文件,仅丢损坏设置)
                System.err.println("[警告] 项目设置文件损坏,已重建: " + file);
                root = MAPPER.createObjectNode();
            }
        }
        ObjectNode perms = root.has("permissions") && root.get("permissions").isObject()
                ? (ObjectNode) root.get("permissions")
                : (ObjectNode) root.putObject("permissions");
        ArrayNode allow = perms.has("allow") && perms.get("allow").isArray()
                ? (ArrayNode) perms.get("allow")
                : (ArrayNode) perms.putArray("allow");
        for (JsonNode node : allow) {
            if (node.isTextual() && node.asText().equals(rule)) {
                return; // 已存在,去重
            }
        }
        allow.add(rule);
        Files.createDirectories(file.getParent());
        String pretty = MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(root);
        Files.writeString(file, pretty + System.lineSeparator(), StandardCharsets.UTF_8,
                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.TRUNCATE_EXISTING);
    }

    private static void appendLayer(PermissionSettings merged, PermissionSettings layer) {
        merged.allow().addAll(layer.allow());
        merged.deny().addAll(layer.deny());
    }

    private static PermissionSettings readFile(Path file, String label) {
        PermissionSettings result = PermissionSettings.empty();
        if (!Files.isRegularFile(file)) {
            return result;
        }
        try {
            JsonNode root = MAPPER.readTree(Files.readString(file, StandardCharsets.UTF_8));
            JsonNode permissions = root.path("permissions");
            readRules(permissions.path("allow"), result.allow());
            readRules(permissions.path("deny"), result.deny());
        } catch (IOException e) {
            System.err.println("[警告] " + label + "解析失败,已跳过该层: " + file + " (" + e.getMessage() + ")");
        }
        return result;
    }

    private static void readRules(JsonNode node, List<String> target) {
        if (node.isArray()) {
            for (JsonNode rule : node) {
                if (rule.isTextual() && !rule.asText().isBlank()) {
                    target.add(rule.asText());
                }
            }
        }
    }
}