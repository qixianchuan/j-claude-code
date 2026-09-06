package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;

/**
 * Write 工具(FR-13 / ADR-003):新建/覆盖文件。
 * - 路径必须在 cwd 内(PathSafety);
 * - 覆盖既有文件视为写操作,由权限门询问(本工具 readOnly=false);
 * - 写入成功后记录到 FileStateCache(后续 Edit 直接可用)。
 */
public final class WriteTool implements Tool {

    public static final String NAME = "Write";

    @Override
    public ToolSpec spec() {
        ObjectNode properties = JsonNodeFactory.instance.objectNode();
        properties.putObject("file_path").put("type", "string")
                .put("description", "要写入的文件路径(相对工作目录;父目录不存在时自动创建)");
        properties.putObject("content").put("type", "string")
                .put("description", "完整文件内容");

        ObjectNode parameters = JsonNodeFactory.instance.objectNode();
        parameters.put("type", "object");
        parameters.set("properties", properties);
        parameters.putArray("required").add("file_path").add("content");
        return new ToolSpec(NAME,
                "创建新文件或覆盖已有文件(整文件写入;小改动优先用 Edit)。",
                parameters, false, true);
    }

    @Override
    public ToolResult invoke(ToolContext ctx, JsonNode input)
            throws ToolException, IOException {
        Path target = PathSafety.resolveInside(ctx.cwd(), input.path("file_path").asText(""));
        String content = input.path("content").asText("");

        Path parent = target.getParent();
        if (parent != null && !Files.exists(parent)) {
            Files.createDirectories(parent);
        }
        boolean existed = Files.exists(target);
        Files.writeString(target, content, StandardCharsets.UTF_8);

        FileTime mtime = Files.getLastModifiedTime(target);
        ctx.fileState().markRead(target, mtime.toMillis(), Files.size(target));

        return ToolResult.of((existed ? "已覆盖" : "已新建") + " " + target.getFileName() + "("
                + content.length() + " 字符)");
    }
}
