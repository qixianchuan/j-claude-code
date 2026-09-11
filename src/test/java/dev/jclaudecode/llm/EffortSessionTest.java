package dev.jclaudecode.llm;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * /effort 会话内调档(notes/376,阶段十 G62):
 * 会话覆盖优先于环境变量、非法值拒绝、清除回落、状态查询。
 */
class EffortSessionTest {

    @AfterEach
    void clearOverride() {
        ModelDialect.setSessionEffort(null); // 静态状态必须复位,防污染其它测试
    }

    @Test
    void sessionOverrideTakesPrecedenceOverEnv() {
        ModelDialect.setSessionEffort("high");
        assertEquals("high", ModelDialect.reasoningEffort(), "会话覆盖必须优先于环境变量");
        assertEquals("high", ModelDialect.sessionEffort());
    }

    @Test
    void clearFallsBackToEnvSemantics() {
        ModelDialect.setSessionEffort("low");
        ModelDialect.setSessionEffort(null);
        assertNull(ModelDialect.sessionEffort());
        // 环境变量未设时 reasoningEffort 为 null(不发送)——无覆盖即回落
        assertNull(ModelDialect.reasoningEffort());
    }

    @Test
    void invalidLevelRejected() {
        assertThrows(IllegalArgumentException.class, () -> ModelDialect.setSessionEffort("ultra"));
        assertThrows(IllegalArgumentException.class, () -> ModelDialect.setSessionEffort(""));
        assertNull(ModelDialect.sessionEffort(), "设置失败不得留下半生效状态");
    }

    @Test
    void caseIsNormalized() {
        ModelDialect.setSessionEffort("HIGH");
        assertEquals("high", ModelDialect.sessionEffort(), "大小写归一");
    }

    @Test
    void effortLineSetsShowsAndClears() {
        var checker = (java.util.function.Predicate<String>) m -> true;
        String set = dev.jclaudecode.cli.Cli.effortLine("medium", checker, "gpt-5");
        assertTrue(set.contains("已设置会话推理强度: medium"), set);
        assertEquals("medium", ModelDialect.sessionEffort());

        String show = dev.jclaudecode.cli.Cli.effortLine("", checker, "gpt-5");
        assertTrue(show.contains("会话覆盖 medium"), show);

        String off = dev.jclaudecode.cli.Cli.effortLine("off", checker, "gpt-5");
        assertTrue(off.contains("已清除"), off);
        assertNull(ModelDialect.sessionEffort());
    }

    @Test
    void effortLineRejectsInvalidAndReportsUnsupportedModel() {
        String invalid = dev.jclaudecode.cli.Cli.effortLine("ultra",
                m -> true, "gpt-5");
        assertTrue(invalid.contains("minimal"), invalid);

        // 不支持 reasoning_effort 的模型:设置可执行,但文案必须明确"暂不生效"
        String unsupported = dev.jclaudecode.cli.Cli.effortLine("low", m -> false, "claude-x");
        assertTrue(unsupported.contains("不支持"), unsupported);
        assertEquals("low", ModelDialect.sessionEffort());
        ModelDialect.setSessionEffort(null);
    }
}
