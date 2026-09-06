package dev.jclaudecode;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * native-image 元数据守护测试(notes/17 §5 + notes/27 方向5 补强):
 * 1. reflect-config.json 存在且为合法 JSON 数组(round 14 基线);
 * 2. 守护"配置与代码一致":项目 JSON 全程 Jackson tree-model(ADR-007),
 *    主代码若出现显式反射调用(Class.forName/getMethod/...),必须同步补
 *    reflect-config 条目 —— 测试红即提醒,防"悄悄引入 POJO 绑定忘配 native"回归。
 */
class NativeConfigTest {

    private static final Pattern REFLECTION_USE = Pattern.compile(
            "Class\\.forName\\(|\\.getDeclaredMethod\\(|\\.getMethod\\(|\\.getDeclaredConstructor\\(|\\.getConstructor\\(|\\.newInstance\\(");

    @Test
    void reflectionConfigExistsAndIsValidJsonArray() throws Exception {
        try (InputStream in = NativeConfigTest.class.getResourceAsStream(
                "/META-INF/native-image/dev.jclaudecode/reflect-config.json")) {
            assertNotNull(in, "reflect-config.json 应存在于 src/main/resources");
            ObjectMapper mapper = new ObjectMapper();
            JsonNode root = mapper.readTree(in);
            assertTrue(root.isArray(), "reflect-config.json 应为 JSON 数组");
        }
    }

    /** 守护:主代码显式反射调用 → 反射配置须有对应条目(见 README:tracing agent 生成)。 */
    @Test
    void reflectionUsesInMainCodeRequireConfigEntries() throws Exception {
        List<String> reflectionLines = findReflectionUses();
        if (reflectionLines.isEmpty()) {
            return; // 无反射调用(tree-model 现状)→ 空数组配置正确,无需条目
        }
        JsonNode config = readConfig();
        // 只要求"确有配置条目" + 逐条给指引:无法自动关联类名,给出人工核对指引
        assertTrue(config.size() > 0,
                "主代码出现反射调用但 reflect-config.json 为空!\n"
                        + "用法:用 tracing agent 生成配置后再提交(见 native-image README)。\n"
                        + "反射调用位置:\n  " + String.join("\n  ", reflectionLines));
    }

    /** 收集主代码里显式反射调用的文件:行 文本。 */
    private static List<String> findReflectionUses() throws IOException {
        List<String> hits = new ArrayList<>();
        Path mainRoot = Path.of("src", "main", "java");
        if (!Files.isDirectory(mainRoot)) {
            return hits;
        }
        try (Stream<Path> files = Files.walk(mainRoot)) {
            for (Path file : (Iterable<Path>) files.filter(p -> p.toString().endsWith(".java"))::iterator) {
                List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                for (int i = 0; i < lines.size(); i++) {
                    if (REFLECTION_USE.matcher(lines.get(i)).find()) {
                        hits.add(file + ":" + (i + 1) + " " + lines.get(i).strip());
                    }
                }
            }
        }
        return hits;
    }

    private static JsonNode readConfig() throws Exception {
        try (InputStream in = NativeConfigTest.class.getResourceAsStream(
                "/META-INF/native-image/dev.jclaudecode/reflect-config.json")) {
            assertNotNull(in, "reflect-config.json 应存在");
            return new ObjectMapper().readTree(in);
        }
    }
}
