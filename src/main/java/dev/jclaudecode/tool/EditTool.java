package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Edit 工具(FR-12 / ADR-003):基于字符串的精确替换。
 * 校验链(notes/02 §D Edit 契约):
 * 1. new_string ≠ old_string(模型侧失误防护);
 * 2. read-before-write:文件必须先经 Read 记录到 FileStateCache;
 * 3. mtime 过期校验:读取后被外部改动 → 拒绝;
 * 4. <b>内容指纹校验(round 497)</b>:重读到的内容必须与 Read 时记下的 SHA-256 一致 ——
 *    mtime+size 挡不住"同大小改写 / mtime 粒度粗",那两类会让外部改动被静默覆盖;
 * 5. old_string 必须存在,且(除非 replace_all)在文件中唯一;
 * 6. 写入成功后刷新缓存记录(含新指纹)。
 *
 * <p><b>原子区(round 497)</b>:第 4~6 步在<b>独占文件锁</b>内完成,对"同为 jcc 的写入者"
 * 提供互斥;不参与加锁的外部写入者仍可能落在两次校验之间 —— 本工具如实收窄窗口,
 * 不声称消灭竞态。
 *
 * 不变量:只替换命中的字面片段——{@code updated} 由原文做精确替换得来,因此不会悄悄改动
 * 无关内容(注释、导入、行尾)的字节。落盘(审查 P0)先写同目录临时文件再原子 move,整体重写
 * 也不会有半截文件,目标要么是旧内容、要么是新内容。写入固定用 UTF-8,读取失败
 * (二进制/GBK)按可读错误拒绝。
 *
 * 协作:{@link PathSafety} 保证目标在 cwd 内,{@link FileStateCache} 提供 read-before-write
 * 与 mtime 过期校验所需的读时状态,{@link PermissionGate} 在执行前按 readOnly=false 询问。
 */
public final class EditTool implements Tool {

    public static final String NAME = "Edit";

    /**
     * @return 本工具的契约:必填 {@code file_path} / {@code old_string} / {@code new_string},
     *         可选 {@code replace_all};readOnly=false、destructive=false
     *         (覆盖既有内容是写操作,但是局部的、可回退的)
     */
    @Override
    public ToolSpec spec() {
        ObjectNode properties = JsonNodeFactory.instance.objectNode();
        properties.putObject("file_path").put("type", "string")
                .put("description", "要修改的文件路径(相对工作目录;请先 Read 该文件)");
        properties.putObject("old_string").put("type", "string")
                .put("description", "要替换的原文(必须在文件中唯一出现;建议含 2-3 行上下文)");
        properties.putObject("new_string").put("type", "string")
                .put("description", "替换后的新文本(必须与 old_string 不同)");
        properties.putObject("replace_all").put("type", "boolean")
                .put("description", "true = 替换所有出现(默认 false,仅允许唯一匹配)");

        ObjectNode parameters = JsonNodeFactory.instance.objectNode();
        parameters.put("type", "object");
        parameters.set("properties", properties);
        parameters.putArray("required").add("file_path").add("old_string").add("new_string");
        return new ToolSpec(NAME,
                "对文件做精确文本替换(只改你指定的片段)。",
                parameters, false, false);
    }

    /**
     * 对目标文件做一次精确文本替换。
     *
     * <p>前置条件:① 该文件必须已经过 Read({@link FileStateCache} 里有记录);
     * ② 读取之后文件 mtime 未变;③ {@code old_string} 非空且与 {@code new_string} 不同;
     * ④ 未开 {@code replace_all} 时 {@code old_string} 在文件中恰出现一次。
     * 任一条不满足都抛 {@link ToolException},不做任何写入(先校验后落盘)。
     *
     * <p>边界行为:文件路径为空 → {@link PathSafety} 抛错;目标不存在或不是普通文件 → 抛错;
     * 写入完成后用<b>写后</b>的真实 mtime/size 刷新缓存,使同一轮内的连续 Edit 不被误判为
     * "被外部修改过"。
     *
     * @param ctx   工具上下文(提供工作目录与文件状态缓存)
     * @param input 模型入参:{@code file_path} / {@code old_string} / {@code new_string}
     *              / {@code replace_all}(默认 false)
     * @return 汇总文本:替换处数、文件名、旧片段与新片段
     * @throws ToolException 参数非法、越界、未先读、mtime 过期、内容指纹不一致、
 *                       取不到独占锁、old_string 缺失或不唯一、非 UTF-8 文本
     * @throws IOException   文件系统读写失败
     */
    @Override
    public ToolResult invoke(ToolContext ctx, JsonNode input)
            throws ToolException, IOException {
        Path target = PathSafety.resolveInside(ctx.cwd(), input.path("file_path").asText(""));
        String oldString = input.path("old_string").asText("");
        String newString = input.path("new_string").asText("");
        boolean replaceAll = input.path("replace_all").asBoolean(false);

        if (oldString.isEmpty()) {
            throw new ToolException("old_string 不能为空。");
        }
        if (oldString.equals(newString)) {
            throw new ToolException("new_string 必须与 old_string 不同。");
        }
        if (!Files.isRegularFile(target)) {
            throw new ToolException("文件不存在或不可编辑: " + target);
        }

        // read-before-write + mtime 过期校验(ADR-003)
        FileStateCache.FileState recorded = ctx.fileState().get(target);
        if (recorded == null) {
            throw new ToolException("请先用 Read 读取该文件,再执行 Edit: " + target.getFileName());
        }
        FileTime mtime = Files.getLastModifiedTime(target);
        if (mtime.toMillis() != recorded.mtimeMillis()) {
            throw new ToolException("文件在读取后被外部修改过(mtime 变化),请重新 Read 后再 Edit: "
                    + target.getFileName());
        }

        // 替换处数:在锁内算出,锁外要用于汇总文本,故先声明
        int occurrences;
        // updated 需带出锁区:实际落盘(临时文件 → 原子 move)放到锁与通道都关闭之后执行。
        // R497:"重读 → 校验 → 快照"整体放进独占锁,对同为 jcc 的写入者互斥;
        // 用 tryLock 而不是 lock:拿不到锁时明确报错,而不是无限期阻塞在别人的写入上
        // (极端情况是另一个进程卡死,阻塞会把本会话一起拖住);代价是并发编辑同一文件时
        // 后到者要重试一次,这个代价可接受。
        String updated;
        try (FileChannel channel = FileChannel.open(target,
                StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            FileLock lock;
            try {
                lock = channel.tryLock();
            } catch (OverlappingFileLockException e) {
                lock = null; // 本进程内已有线程持锁
            }
            if (lock == null) {
                throw new ToolException("文件正被写入(取不到独占锁),请稍后重试: " + target.getFileName());
            }
            try {
                byte[] raw = readAllBytes(channel);
                // R497:内容指纹必须与 Read 时一致。两个 null 表示"都无法校验",
                // 只能退回第 3 步的 mtime+size 口径 —— 不得当作一致。
                String recordedHash = recorded.contentHash();
                if (recordedHash != null) {
                    String currentHash = FileFingerprint.sha256OfBytes(raw);
                    if (!recordedHash.equals(currentHash)) {
                        throw new ToolException("文件内容在读取后被外部改写过(内容指纹不一致),"
                                + "请重新 Read 后再 Edit: " + target.getFileName());
                    }
                }
                String content = decodeUtf8(target, raw);

                // 统计出现次数
                occurrences = countOccurrences(content, oldString);
                if (occurrences == 0) {
                    throw new ToolException("old_string 在文件中不存在(注意大小写与引号风格)。");
                }
                if (!replaceAll && occurrences > 1) {
                    throw new ToolException("old_string 在文件中出现 " + occurrences + " 次,不唯一;"
                            + "请补充上下文使其唯一,或显式设置 replace_all=true。");
                }

                // 两条分支必须同为"字面替换":newString 是替换串,$ / \ 在其中是元字符。
                // 未 quoteReplacement 时 "cost: $1" 抛 IndexOutOfBoundsException,
                // "C:\tmp" 被静默吞掉反斜杠 —— 与 replace_all 分支语义不一致(审查 round 28 修复)。
                updated = replaceAll
                        ? content.replace(oldString, newString)
                        : content.replaceFirst(Pattern.quote(oldString), Matcher.quoteReplacement(newString));
                // 落盘前快照(notes/367,阶段十 G56):所有校验已过、只差写盘,此刻的内容
                // 就是"这次修改之前"的状态;/restore 依据它回滚。
                // R507(审查 §2.1):用已在锁内读到的 raw 写快照,不走 Files.copy —— 否则
                // Windows 强制锁下第二次打开目标文件必抛 FileSystemException,被吞成警告,
                // 导致每次 Edit 都静默没有检查点。
                ctx.checkpoints().recordBytes(EditTool.NAME, target, raw);
            } finally {
                lock.release();
            }
        }
        // 锁与通道均已关闭,再做原子替换(审查 P0):同目录临时文件 + ATOMIC_MOVE 覆盖,
        // 替代原先锁内通道上 truncate(0)+重写 —— 原地截断再写若在崩溃/磁盘满中途中止会留下
        // 半截文件。此时 move 不再触碰任何已打开/已加锁的句柄,Windows 下也不会撞 AccessDenied。
        atomicReplace(target, updated);

        // 写后刷新缓存(必须用写后的真实 mtime —— 写入已改变 mtime,若记录写前的旧值,
        // 同一轮对同文件的第二次 Edit 会被误判"外部修改过",notes/28 守护测试捕获的真实 bug)。
        // R497:指纹必须一并刷新,否则第二次 Edit 必然撞上"内容指纹不一致"。
        ctx.fileState().markRead(target, Files.getLastModifiedTime(target).toMillis(), Files.size(target),
                FileFingerprint.sha256OfFile(target));

        String summary = "已替换 " + (replaceAll ? occurrences : 1) + " 处 → " + target.getFileName()
                + "\n旧: " + oldString
                + "\n新: " + newString;
        return ToolResult.of(summary);
    }

    /**
     * 从已打开的通道读全文(从头读,不受当前位置影响)。
     *
     * <p>用它而不是 {@code Files.readString}:内容指纹与解码都要基于<b>同一份字节</b>,
     * 且必须与随后的写入共用同一个通道,锁才真正覆盖整个"读→写"过程。
     *
     * @param channel 已打开的读写通道
     * @return 文件全部字节
     * @throws IOException 读失败
     */
    private static byte[] readAllBytes(FileChannel channel) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        java.nio.ByteBuffer buffer = java.nio.ByteBuffer.allocate(8192);
        channel.position(0);
        while (channel.read(buffer) > 0) {
            buffer.flip();
            out.write(buffer.array(), 0, buffer.limit());
            buffer.clear();
        }
        return out.toByteArray();
    }

    /**
     * 严格 UTF-8 解码;非文本(二进制/GBK 等)转成可读的 {@link ToolException},
     * 避免把 {@code Input length = 1} 这类底层信息直接抛给模型(模型无法据此纠正)。
     *
     * @param target 目标文件(仅用于错误信息)
     * @param raw    文件字节
     * @return 文件全文
     * @throws ToolException 文件不是合法 UTF-8 文本
     */
    private static String decodeUtf8(Path target, byte[] raw) throws ToolException {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(raw))
                    .toString();
        } catch (CharacterCodingException e) {
            throw new ToolException("文件不是 UTF-8 文本(疑似二进制或 GBK 编码),无法按文本编辑: "
                    + target.getFileName());
        }
    }

    /**
     * 原子落盘(审查 P0):先写同目录临时文件,再 ATOMIC_MOVE 覆盖目标。
     *
     * <p>与原先在锁内通道上 {@code truncate(0)+重写} 的差别:原地截断再写若在崩溃/磁盘满
     * 中途中止会留下截到一半的半截文件;而 tmp+move 让目标要么是旧内容、要么是新内容。
     * 临时文件与目标同目录,保证 {@code ATOMIC_MOVE} 不跨卷;个别文件系统不支持时退化为
     * 普通替换(仍比原地截断安全)。
     *
     * <p><b>临时文件名必须唯一</b>(R523,审查挂账):此前固定 {@code <目标>.tmp},
     * 跨进程/跨线程并发编辑<b>同一个</b>文件时会共用同一条 tmp 路径 —— 后写者把前者的
     * 内容覆盖掉,或前者的 move 把后者的 tmp 移走、让后者撞 {@code NoSuchFileException}。
     * 两个 jcc 实例(或一个实例里的并行工具批)同时改 {@code pom.xml} 是真实场景。
     * {@code pid + nanoTime} 对跨进程与同进程并发都互不相同;nanoTime 单调递增,
     * 同一进程内不会重现,故不需要再加随机数。
     *
     * <p><b>刻意不用 {@link Files#createTempFile}</b>:它在 POSIX 上按 0600 建文件,
     * 经 ATOMIC_MOVE 之后目标的权限会被静默改成 0600 —— 而 {@code Files.writeString}
     * 走的是进程 umask(通常 0644)。那是个比并发更难发现的回归(权限悄悄收紧,
     * 别人突然读不了你的文件)。自造唯一名 + writeString 保持原有权限语义不变。
     *
     * @param target 目标文件
     * @param text   要落盘的新全文
     * @throws IOException 写临时文件或移动失败
     */
    private static void atomicReplace(Path target, String text) throws IOException {
        Path tmp = PathSafety.uniqueTempSibling(target);
        try {
            Files.writeString(tmp, text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            // 落盘失败别留孤儿 tmp(唯一名之后残留文件可追溯到具体哪一次调用)
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // 清理失败不影响主异常的传播
            }
            throw e;
        }
        try {
            Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * 统计不重叠出现的次数(每次匹配后跳过整个 needle)。
     *
     * <p>按不重叠计数而非滑动窗口:后续 {@code replaceAll} 分支走 {@code String#replace},
     * 它同样是不重叠替换,两者口径必须一致,否则"报 2 处、实际换 2 处"才对得上。
     *
     * @param haystack 被搜索的文本
     * @param needle   待查找的字面量
     * @return 出现次数(0 表示不存在)
     */
    private static int countOccurrences(String haystack, String needle) {
        int count = 0;
        int index = 0;
        while ((index = haystack.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }
}
