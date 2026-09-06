package dev.jclaudecode;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.InputStream;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** native-image 元数据守护测试(notes/17 §5):反射配置必须存在且为合法 JSON 数组。 */
class NativeConfigTest {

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
}