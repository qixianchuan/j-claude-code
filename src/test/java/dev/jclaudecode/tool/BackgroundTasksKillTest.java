package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R462/463(G85):后台任务 kill 与轮末完成通知。
 */
class BackgroundTasksKillTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path dir;

    /** 起一个真实后台任务并返回任务号。 */
    private String startTask(String marker) throws Exception {
        BashTool tool = new BashTool();
        return tool.invoke(new ToolContext(dir), com.fasterxml.jackson.databind.node.JsonNodeFactory.instance
                .objectNode()
                .put("command", "echo " + marker)
                .put("background", true)).content();
    }

    private BackgroundTasks tasks() {
        return new BackgroundTasks(dir);
    }

    @Test
    void killTerminatesRunningTask() throws Exception {
        // 长睡任务(Windows 上走 PS 包装;kill 级联杀树)
        BashTool tool = new BashTool();
        tool.invoke(new ToolContext(dir), com.fasterxml.jackson.databind.node.JsonNodeFactory.instance
                .objectNode()
                .put("command", "ping -n 120 127.0.0.1 > nul 2>&1")
                .put("background", true));

        String listing = tasks().list();
        assertTrue(listing.contains("运行中"), "前置:任务应为运行中: " + listing);
        int seq = Integer.parseInt(listing.split("#")[1].split(" ")[0]);

        String result = tasks().kill(seq);
        assertTrue(result.contains("#" + seq), result);
        // 进程应在数秒内退出(Windows taskkill /T 或 POSIX destroy)
        boolean gone = false;
        for (int i = 0; i < 10 && !gone; i++) {
            gone = tasks().list().contains("已结束");
            if (!gone) {
                Thread.sleep(500);
            }
        }
        assertTrue(gone, "kill 后任务应变为已结束: " + tasks().list());
    }

    @Test
    void killUnknownSeqReportsMissing() {
        assertTrue(tasks().kill(9999).contains("未找到"));
    }

    @Test
    void finishedNoticeReportsOnce() throws Exception {
        startTask("bg-notice-marker-r463");
        // 等任务结束
        boolean done = false;
        for (int i = 0; i < 20 && !done; i++) {
            done = tasks().list().contains("已结束");
            if (!done) {
                Thread.sleep(500);
            }
        }
        // 第一次通知非空且含任务信息;第二次为 null(.notified 标记)
        String first = tasks().finishedNotice();
        assertNotNull(first, "首次通知应非空");
        assertTrue(first.contains("已结束"), first);
        assertNull(tasks().finishedNotice(), "第二次通知应为 null(防重复)");
    }
}
