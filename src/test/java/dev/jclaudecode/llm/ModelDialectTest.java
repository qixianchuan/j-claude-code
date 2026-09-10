package dev.jclaudecode.llm;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 新模型方言(notes/336):o 系列/gpt-5 用 max_completion_tokens,老模型行为不变。 */
class ModelDialectTest {

    @Test
    void reasoningFamiliesNeedMaxCompletionTokens() {
        for (String m : new String[]{"o1", "o1-mini", "o3", "o3-mini", "o4-mini", "gpt-5", "gpt-5-mini",
                "openai/o1", "vendor/gpt-5-nano", "O1-MINI"}) {
            assertTrue(ModelDialect.usesMaxCompletionTokens(m, Map.of()), m + " 应走 max_completion_tokens");
        }
    }

    @Test
    void classicModelsKeepMaxTokens() {
        for (String m : new String[]{"gpt-4o", "gpt-4o-mini", "gpt-4.1", "opus", "claude-sonnet-4-6",
                "deepseek-chat", "gpt-4", "omni-model", ""}) {
            assertFalse(ModelDialect.usesMaxCompletionTokens(m, Map.of()), m + " 应继续用 max_tokens");
        }
    }

    @Test
    void familyStripsVendorPrefixAndLowercases() {
        assertEquals("gpt-5", ModelDialect.family("OpenAI/GPT-5"));
        assertEquals("o3-mini", ModelDialect.family("o3-mini"));
        assertEquals("", ModelDialect.family(null));
        assertEquals("", ModelDialect.family("   "));
    }

    @Test
    void envCanForceTokenField() {
        assertFalse(ModelDialect.usesMaxCompletionTokens("o3",
                Map.of("JCC_OPENAI_TOKEN_FIELD", "max_tokens")), "自建网关可能两者都收,给逃生口");
        assertTrue(ModelDialect.usesMaxCompletionTokens("gpt-4o",
                Map.of("JCC_OPENAI_TOKEN_FIELD", "max_completion_tokens")));
        // 非法取值不生效,回落到按模型判定
        assertTrue(ModelDialect.usesMaxCompletionTokens("o3",
                Map.of("JCC_OPENAI_TOKEN_FIELD", "whatever")));
    }

    @Test
    void applyTokenLimitWritesTheRightField() {
        ObjectNode body = JsonNodeFactory.instance.objectNode();
        assertEquals("max_tokens", ModelDialect.applyTokenLimit(body, "gpt-4o-mini", 8192));
        assertEquals(8192, body.get("max_tokens").asInt());
        assertFalse(body.has("max_completion_tokens"));

        ObjectNode body2 = JsonNodeFactory.instance.objectNode();
        assertEquals("max_completion_tokens", ModelDialect.applyTokenLimit(body2, "o3-mini", 4096));
        assertEquals(4096, body2.get("max_completion_tokens").asInt());
        assertFalse(body2.has("max_tokens"), "推理系模型不应再带 max_tokens,否则 400");
    }

    @Test
    void reasoningEffortOnlyForSupportingModels() {
        assertTrue(ModelDialect.supportsReasoningEffort("o3-mini"));
        assertTrue(ModelDialect.supportsReasoningEffort("gpt-5"));
        assertFalse(ModelDialect.supportsReasoningEffort("gpt-4o"));
    }

    @Test
    void reasonEffortEnvIsValidated() {
        // 未设置时返回 null(不发送)
        String e = ModelDialect.reasoningEffort();
        assertTrue(e == null || ModelDialect.EFFORT_LEVELS.contains(e), "非法值必须被过滤: " + e);
        assertNotNull(ModelDialect.EFFORT_LEVELS);
        assertEquals(4, ModelDialect.EFFORT_LEVELS.size());
    }
}
