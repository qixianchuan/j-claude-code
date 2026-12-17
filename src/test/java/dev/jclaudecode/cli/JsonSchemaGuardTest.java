package dev.jclaudecode.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 结构化输出约束(notes/339):提示词约束 + 结果严格校验。
 * 校验口径刻意保守——不做的部分必须"漏报"而不是"虚报通过"。
 */
class JsonSchemaGuardTest {

    private static final String OBJ_SCHEMA = """
            {"type":"object","required":["files","count"],
             "properties":{"files":{"type":"array"},"count":{"type":"integer"}}}""";

    @TempDir
    Path dir;

    // ---- 读取 ----

    @Test
    void readsInlineJsonAndFile() throws IOException {
        assertEquals(OBJ_SCHEMA.strip(), JsonSchemaGuard.readSchema(OBJ_SCHEMA.strip()));
        Path f = dir.resolve("s.json");
        Files.writeString(f, OBJ_SCHEMA, StandardCharsets.UTF_8);
        assertTrue(JsonSchemaGuard.readSchema(f.toString()).contains("required"));
    }

    @Test
    void missingSchemaFileFailsLoudly() {
        assertThrows(IOException.class, () -> JsonSchemaGuard.readSchema("no/such/schema.json"));
        assertThrows(IOException.class, () -> JsonSchemaGuard.readSchema("  "));
        assertThrows(IOException.class, () -> JsonSchemaGuard.readSchema(null));
    }

    /** 第 24 批:非法路径字符应转 IOException(调用方据此退出码 2),不能抛未检查异常。 */
    @Test
    void invalidSchemaPathFailsAsReadableIOException() {
        IOException e = assertThrows(IOException.class,
                () -> JsonSchemaGuard.readSchema("bad\u0000schema.json"));
        assertTrue(e.getMessage().contains("无效的 JSON Schema 路径"), "message=" + e.getMessage());
    }

    @Test
    void instructionEmbedsSchema() {
        String ins = JsonSchemaGuard.instruction(OBJ_SCHEMA);
        assertTrue(ins.contains("只输出一个 JSON"));
        assertTrue(ins.contains("required"));
        assertTrue(ins.contains("不要用 Markdown 代码块"));
    }

    // ---- 校验 ----

    @Test
    void validObjectPasses() {
        assertNull(JsonSchemaGuard.validate("{\"files\":[\"a\"],\"count\":1}", OBJ_SCHEMA));
    }

    @Test
    void fencedOutputIsAccepted() {
        // 模型很爱加围栏;不剥围栏会造成"明明合规却判失败"
        assertNull(JsonSchemaGuard.validate("```json\n{\"files\":[],\"count\":0}\n```", OBJ_SCHEMA));
        assertNull(JsonSchemaGuard.validate("```\n{\"files\":[],\"count\":0}\n```", OBJ_SCHEMA));
    }

    @Test
    void notJsonFails() {
        String err = JsonSchemaGuard.validate("好的,我完成了这个任务。", OBJ_SCHEMA);
        assertNotNull(err);
        assertTrue(err.contains("不是合法 JSON"), err);
    }

    @Test
    void missingRequiredFieldFails() {
        String err = JsonSchemaGuard.validate("{\"files\":[]}", OBJ_SCHEMA);
        assertNotNull(err);
        assertTrue(err.contains("count"), err);
    }

    @Test
    void wrongFieldTypeFails() {
        String err = JsonSchemaGuard.validate("{\"files\":[],\"count\":\"三\"}", OBJ_SCHEMA);
        assertNotNull(err);
        assertTrue(err.contains("$.count"), err);
        assertTrue(err.contains("integer"), err);
    }

    @Test
    void wrongTopLevelTypeFails() {
        String err = JsonSchemaGuard.validate("[1,2,3]", OBJ_SCHEMA);
        assertNotNull(err);
        assertTrue(err.contains("期望 object"), err);
    }

    @Test
    void emptyOutputFails() {
        assertNotNull(JsonSchemaGuard.validate("   ", OBJ_SCHEMA));
        assertNotNull(JsonSchemaGuard.validate(null, OBJ_SCHEMA));
    }

    @Test
    void noSchemaMeansNoConstraint() {
        assertNull(JsonSchemaGuard.validate("随便什么文本", null));
        assertNull(JsonSchemaGuard.validate("随便什么文本", "  "));
    }

    @Test
    void unknownKeywordsAreNotFalselyReported() {
        // $ref / oneOf 等本仓不校验的关键字:必须放过(漏报),不能假装通过也不能误判失败
        String withRef = "{\"type\":\"object\",\"properties\":{\"x\":{\"$ref\":\"#/definitions/Y\"}}}";
        assertNull(JsonSchemaGuard.validate("{\"x\":{\"any\":1}}", withRef));

        String looseSchema = "{\"$schema\":\"http://json-schema.org/draft-07/schema#\"}";
        assertNull(JsonSchemaGuard.validate("{\"whatever\":true}", looseSchema));
    }

    @Test
    void stripFenceHandlesEdgeCases() {
        assertEquals("{}", JsonSchemaGuard.stripFence("```json\n{}\n```"));
        assertEquals("{}", JsonSchemaGuard.stripFence("{}"));
        assertEquals("", JsonSchemaGuard.stripFence(null));
        assertEquals("```", JsonSchemaGuard.stripFence("```"), "只有围栏没内容时原样返回,不崩");
    }

    @Test
    void trailingContentAfterJsonIsRejected() {
        // R541(P1-5)：MAPPER.readTree 只读**第一个** JSON 值并忽略其后一切 ——
        // `{"a":1} 以上是结果` 曾被判为通过，而消费点随后把含尾随文字的原文交给
        // 下游解析（退出码 0 但产物不可解析，比直接报错更难查）。
        // 类注释自订“宁可漏报，不可虚报”，所以这属于违约。
        assertNotNull(JsonSchemaGuard.validate("{\"files\":[],\"count\":1} 以上是结果", OBJ_SCHEMA),
                "JSON 后的额外文字不得算通过");
        assertNotNull(JsonSchemaGuard.validate("{\"files\":[],\"count\":1}{\"files\":[],\"count\":2}", OBJ_SCHEMA),
                "多个 JSON 拼接不算一个合法输出");
        assertNull(JsonSchemaGuard.validate("{\"files\":[],\"count\":1}", OBJ_SCHEMA), "干净输出仍应通过");
        assertNotNull(JsonSchemaGuard.validate("{}{}", OBJ_SCHEMA), "空对象重复同样拦住");
    }
}
