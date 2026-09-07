package dev.jclaudecode.tool;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BashTool 退出码描述测试(notes/48):
 * 常见码返回预期描述;未知码返回空串。
 */
class ExitDescriptionTest {

    @Test
    void exitZeroReturnsEmpty() {
        assertEquals("", BashTool.exitDescription(0), "exit 0 应无描述");
    }

    @Test
    void commonCodesHaveDescriptions() {
        assertEquals("(命令未找到——拼写错误或未安装)", BashTool.exitDescription(127));
        assertEquals("(被强制终止——SIGKILL/超时强杀)", BashTool.exitDescription(137));
        assertEquals("(被 Ctrl+C 中断——SIGINT)", BashTool.exitDescription(130));
        assertEquals("(命令不可执行——权限不足)", BashTool.exitDescription(126));
    }

    @Test
    void unknownCodeReturnsEmpty() {
        assertEquals("", BashTool.exitDescription(42), "未知码应返回空串");
        assertEquals("", BashTool.exitDescription(-1), "负数码应返回空串");
    }
}
