package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;

/**
 * Write 工具(FR-13 / ADR-003):新建/覆盖文件。
 * - 路径必须在 cwd 内(PathSafety);
 * - 覆盖既有文件视为写操作,由权限门询问(本工具 readOnly=false);
 * - 写入成功后记录到 FileStateCache(后续 Edit 直接可用)。
 *
 * 与 Edit 的分工:Write 是整文件覆盖,适合新建或大改;小改动优先 Edit,
 * 因为 Edit 不会触碰无关字节。覆盖既有文件前应当先读(否则会丢掉模型没看到的内容),
 * 这条纪律由系统提示词约束,本工具不强制。
 *
 * 协作:{@link PathSafety} 保证目标在 cwd 内,禁止借 {@code ../../} 或符号链接写到别处;
 * {@link FileStateCache} 在写后登记真实 mtime,使紧随其后的 Edit 能直接通过校验。
 */
public final class WriteTool implements Tool {

    public static final String NAME = "Write";

    /**
     * @return 本工具的契约:必填 {@code file_path} / {@code content};
     *         readOnly=false、destructive=true(整文件覆盖,可能覆盖用户已有内容)
     */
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

    /**
     * 新建或覆盖一个文件(整文件写入 UTF-8)。
     *
     * <p>前置条件:{@code file_path} 非空且解析结果位于 cwd 内,否则
     * {@link PathSafety} 抛 {@link ToolException}。
     *
     * <p>边界行为:{@code content} 缺失时按空串写入(等价于清空/新建空文件);
     * 父目录不存在时自动创建;写入完成后用<b>写后</b>的真实 mtime/size 登记到
     * {@link FileStateCache},让紧随其后的 Edit 无需再读一遍。
     *
     * @param ctx   工具上下文(提供工作目录与文件状态缓存)
     * @param input 模型入参:{@code file_path}(必填)、{@code content}(必填)
     * @return "已新建/已覆盖 文件名(字符数)"
     * @throws ToolException 路径为空或越界
     * @throws IOException   创建目录或写文件失败
     */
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
        // 落盘前快照(notes/367,阶段十 G56):覆盖场景快照原内容;/restore 依据它回滚。
        // 新建场景(existed=false)无可快照,record 内部跳过——新建文件不在恢复范围
        ctx.checkpoints().record(WriteTool.NAME, List.of(target));
        // 原子写(审查 P0):先写同目录临时文件,再 ATOMIC_MOVE 覆盖。原先 Files.writeString
        // 原地截断再写,崩溃/磁盘满时会在目标上留下截到一半的半截文件;tmp+move 让目标要么是
        // 旧内容、要么是新内容。临时文件与目标同目录保证 ATOMIC_MOVE 不跨卷;个别文件系统
        // 不支持 ATOMIC_MOVE 时退化为普通替换(仍比原地截断安全)。
        // R523(审查挂账):临时名必须唯一 —— 固定 <目标>.tmp 会让并发编辑同一文件的两个
        // 进程互相覆盖/撞 NoSuchFile,见 PathSafety.uniqueTempSibling。
        Path tmp = PathSafety.uniqueTempSibling(target);
        Files.writeString(tmp, content, StandardCharsets.UTF_8);
        try {
            Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }

        // 必须取写后的 mtime:写入已经改变了它,登记写前的值会让随后的 Edit 误判"被外部修改过"
        FileTime mtime = Files.getLastModifiedTime(target);
        // R497:内容指纹按"刚写下去的字节"算 —— 与随后 Edit 重读文件得到的指纹逐字节可比
        ctx.fileState().markRead(target, mtime.toMillis(), Files.size(target),
                FileFingerprint.sha256OfBytes(content.getBytes(StandardCharsets.UTF_8)));

        return ToolResult.of((existed ? "已覆盖" : "已新建") + " " + target.getFileName() + "("
                + content.length() + " 字符)");
    }
}
