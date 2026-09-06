package dev.jclaudecode.loop;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 系统提示词分层组装测试(ADR-011 / notes/26):
 * - 无 override → 内置 DEFAULT;有 override → 覆盖默认(L3)
 * - systemAppend 追加在末尾(L1)
 * - 动态上下文段含 {cwd, platform, date}(纯函数,无 LLM 调用)
 */
class SystemPromptsTest {

    @Test
    void noOverrideUsesDefaultPrompt() {
        String result = SystemPrompts.build(null, null, "/work", "Windows");
        assertTrue(result.contains("你是 jClaudeCode"));
        assertTrue(result.contains("工具使用纪律"));
    }

    @Test
    void overrideReplacesDefault() {
        String result = SystemPrompts.build("你是我的专属助手,只讲英语。", null, "/work", "Windows");
        assertTrue(result.startsWith("你是我的专属助手,只讲英语。"));
        assertFalse(result.contains("你是 jClaudeCode"), "override 应覆盖 DEFAULT 而非叠加");
    }

    @Test
    void blankOverrideFallsBackToDefault() {
        String result = SystemPrompts.build("   ", null, "/work", "Windows");
        assertTrue(result.contains("你是 jClaudeCode"));
    }

    @Test
    void appendLandsAtEndBeforeDynamicSection() {
        String result = SystemPrompts.build(null, "始终使用小写变量名。", "/work", "Windows");
        int appendIdx = result.indexOf("始终使用小写变量名");
        int envIdx = result.indexOf("## 当前环境");
        assertTrue(appendIdx > 0);
        assertTrue(envIdx > appendIdx, "append(L1) 应在默认内容之后、动态段之前");
    }

    @Test
    void dynamicContextContainsCwdPlatformDate() {
        String result = SystemPrompts.build(null, null, "/home/me/proj", "Linux");
        assertTrue(result.contains("工作目录:/home/me/proj"));
        assertTrue(result.contains("操作系统:Linux"));
        assertTrue(result.contains("当前日期:"), "动态段应含当前日期");
    }

    @Test
    void blankAppendIsIgnored() {
        String result = SystemPrompts.build(null, "  ", "/work", "Windows");
        assertEquals(-1, result.indexOf("  \n"), "空白 append 不应产生多余内容");
        assertTrue(result.contains("## 当前环境"));
    }
}
