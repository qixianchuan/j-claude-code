package dev.jclaudecode.tool;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 会话视角的文件变更预览(notes/384,阶段十一 G72),供 {@code /diff} 使用。
 *
 * <p><b>与 {@code git diff} 的分工</b>:这里回答的不是"工作区相对上次提交改了什么",
 * 而是"<b>这段会话</b>把文件改成了什么样"。数据源是检查点快照(notes/367):
 * 每个文件取本会话**最早**一次快照作基线,与当前内容做行级对照。
 * 因此它的视野与会话生命周期一致,即使中途 git 提交过也照样成立;
 * 反过来,会话之外的手工改动不会被它看见——这是刻意的边界,不是缺陷。
 *
 * <p><b>与 {@code /restore} 的关系</b>:两者共用同一份快照数据,但方向相反——
 * {@code /diff} 只读(看改成什么样),{@code /restore} 写回(把文件退回去)。
 * 先看再退,是这套工具的正常用法。
 *
 * <p><b>零依赖</b>:行级对照用朴素 LCS(动态规划)。超过 {@link #MAX_CELLS} 个单元的大文件
 * 退回"块级对照"(把改动段整块列出),输出里明确标注——宁可粗,不撑爆内存。
 */
public final class ChangeDiff {

    /** 输出行数上限:终端是给人看的,超过就截断并标注。 */
    static final int MAX_OUTPUT_LINES = 400;
    /** LCS 动态规划单元上限(约 2000×2000 行);超过退回块级对照。 */
    static final long MAX_CELLS = 4_000_000L;
    /** hunk 上下文行数。 */
    static final int CONTEXT = 3;

    private ChangeDiff() {
    }

    /** 单个文件的对照结果。 */
    public record FileChange(String path, int added, int removed, List<String> lines,
                             String note) {
    }

    /**
     * 汇总清单:{@code 路径  +增 -删}。
     *
     * @return 人类可读清单;无变更或无可对照基线时给明确说明(不返回空串)
     */
    public static String render(Path cwd, Checkpoints checkpoints) {
        List<FileChange> changes = changes(cwd, checkpoints);
        if (changes.isEmpty()) {
            return "(本会话还没有可对照的文件变更;Edit/Write 修改文件后会在这里出现)";
        }
        StringBuilder sb = new StringBuilder("本会话改过的文件(基线=会话最早快照):");
        int totalAdd = 0;
        int totalRemove = 0;
        for (FileChange c : changes) {
            totalAdd += c.added();
            totalRemove += c.removed();
            sb.append('\n').append("  ").append(c.path());
            if (c.lines() == null) {
                sb.append("  ").append(c.note());
            } else {
                sb.append("  +").append(c.added()).append(" -").append(c.removed());
            }
        }
        sb.append('\n').append("  合计 +").append(totalAdd).append(" -").append(totalRemove);
        sb.append('\n').append("  看单个文件:/diff <路径>");
        return sb.toString();
    }

    /**
     * 单文件对照(带上下文的 hunk 输出)。
     *
     * @param target 相对 cwd 的路径或绝对路径
     * @return 人类可读 diff;文件不在变更集里时明确说明
     */
    public static String renderFile(Path cwd, Checkpoints checkpoints, String target) {
        String wanted = normalize(cwd, target);
        for (FileChange c : changes(cwd, checkpoints)) {
            if (!c.path().equals(wanted)) {
                continue;
            }
            if (c.lines() == null) {
                return c.path() + ": " + c.note();
            }
            StringBuilder sb = new StringBuilder(c.path())
                    .append("  +").append(c.added()).append(" -").append(c.removed());
            if (c.note() != null) {
                sb.append('\n').append("  (").append(c.note()).append(")");
            }
            for (String line : c.lines()) {
                sb.append('\n').append("  ").append(line);
            }
            return sb.toString();
        }
        return "(本会话没有改过 " + wanted + ";/diff 查看变更清单)";
    }

    /** 只要计数(供 TUI 单行 notice)。 */
    public static String summary(Path cwd, Checkpoints checkpoints) {
        List<FileChange> changes = changes(cwd, checkpoints);
        if (changes.isEmpty()) {
            return "本会话无文件变更";
        }
        int add = 0;
        int remove = 0;
        for (FileChange c : changes) {
            add += c.added();
            remove += c.removed();
        }
        return "本会话 " + changes.size() + " 个文件变更(+" + add + " -" + remove
                + ")— REPL /diff 看明细";
    }

    /**
     * 计算本会话的变更集。
     *
     * @return 按基线顺序的变更列表(空=无可对照内容)
     */
    static List<FileChange> changes(Path cwd, Checkpoints checkpoints) {
        Map<String, Checkpoints.Baseline> baselines = checkpoints.sessionBaselines();
        List<FileChange> out = new ArrayList<>();
        for (Checkpoints.Baseline b : baselines.values()) {
            // R542(P2-10)：基线侧与快照侧用同一口径。快照侧（Checkpoints.resolveBlob/restore）已按
            // “manifest 可被篡改”的威胁模型加固，而这里用裸 cwd.resolve —— 实测
            // cwd.resolve("../../Windows/win.ini") 会跳出工作区，/diff 会把区外文件内容逐行当“新内容”打印。
            Path current;
            try {
                current = PathSafety.resolveInside(cwd, b.relativePath());
            } catch (ToolException e) {
                out.add(new FileChange(b.relativePath(), 0, 0, null, "(路径越界,已跳过)"));
                continue;
            }
            if (!b.snapshotAvailable()) {
                out.add(new FileChange(b.relativePath(), 0, 0, null,
                        "(基线快照已过保留期,无法对照)"));
                continue;
            }
            String oldText;
            String newText;
            try {
                oldText = Files.readString(b.snapshotFile(), StandardCharsets.UTF_8);
                if (Files.exists(current) && Files.size(current) > Checkpoints.MAX_BLOB_BYTES) {
                    // 第 25 批:基线快照受 Checkpoints.MAX_BLOB_BYTES(10MB)约束,但当前文件可能
                    // 在会话期间被外部程序改大(不受写工具约束);/diff 若整读几 GB 文件会先 OOM
                    // 再谈对照。与快照同口径拒绝整读,明确告知跳过而不是静默失败。
                    out.add(new FileChange(b.relativePath(), 0, 0, null,
                            "(当前文件超过 " + (Checkpoints.MAX_BLOB_BYTES / (1024 * 1024))
                                    + "MB,跳过行对照)"));
                    continue;
                }
                newText = Files.exists(current)
                        ? Files.readString(current, StandardCharsets.UTF_8)
                        : null;
            } catch (Exception e) {
                // 二进制/非 UTF-8 文件按字节快照保留,但行级对照在这里做不了:如实说明
                out.add(new FileChange(b.relativePath(), 0, 0, null, "(二进制或非 UTF-8,跳过行对照)"));
                continue;
            }
            if (newText == null) {
                // 快照有、现文件没了:被删除或改名——如实报出,不猜
                int removed = split(oldText).size();
                out.add(new FileChange(b.relativePath(), 0, removed, null, "(当前不存在:已删除或改名)"));
                continue;
            }
            if (oldText.equals(newText)) {
                continue; // 内容改回原样:不算变更
            }
            List<String> lines = diffLines(oldText, newText);
            int added = 0;
            int removed = 0;
            for (String l : lines) {
                if (l.startsWith("+")) {
                    added++;
                } else if (l.startsWith("-")) {
                    removed++;
                }
            }
            List<String> compressed = compress(lines, CONTEXT);
            boolean truncated = false;
            if (compressed.size() > MAX_OUTPUT_LINES) {
                compressed = new ArrayList<>(compressed.subList(0, MAX_OUTPUT_LINES));
                truncated = true;
            }
            String note = truncated ? "输出已截断,仅显示前 " + MAX_OUTPUT_LINES + " 行" : null;
            out.add(new FileChange(b.relativePath(), added, removed, compressed, note));
        }
        return out;
    }

    /** 把目标路径规范成与基线一致的相对路径形态(统一分隔符,便于跨平台比对)。 */
    static String normalize(Path cwd, String target) {
        if (target == null || target.isBlank()) {
            return "";
        }
        try {
            // R541-B(P1-1)：Path.of 必须在 try 内。Windows 下 Path.of("a*b") 抛未检查的
            // InvalidPathException（它是 IllegalArgumentException 子类），旧写法落在 try 外，
            // 而 /diff 调用链全程无人接（runRepl 只有 finally），于是一条普通输入
            // （模型给的路径常带 * / glob 片段 / |）就把 REPL 进程敲崩。
            Path p = Path.of(target.strip());
            Path abs = p.isAbsolute() ? p : cwd.resolve(p);
            return cwd.toAbsolutePath().normalize().relativize(abs.toAbsolutePath().normalize())
                    .toString();
        } catch (IllegalArgumentException e) {
            // 非法路径形态或跨盘符无法 relativize：退回原样，不抛
            return target.strip();
        }
    }

    /**
     * 行级对照:先裁公共前后缀(省内存且让 hunk 更聚焦),中段用 LCS 生成 +/-/空格 行。
     *
     * @return 每行前缀 {@code +}(新增)/{@code -}(删除)/空格(上下文)
     */
    static List<String> diffLines(String oldText, String newText) {
        List<String> a = split(oldText);
        List<String> b = split(newText);
        int head = 0;
        while (head < a.size() && head < b.size() && a.get(head).equals(b.get(head))) {
            head++;
        }
        int tail = 0;
        while (tail < a.size() - head && tail < b.size() - head
                && a.get(a.size() - 1 - tail).equals(b.get(b.size() - 1 - tail))) {
            tail++;
        }
        List<String> aMid = a.subList(head, a.size() - tail);
        List<String> bMid = b.subList(head, b.size() - tail);

        List<String> out = new ArrayList<>();
        for (int i = 0; i < head; i++) {
            out.add(" " + a.get(i));
        }
        if ((long) aMid.size() * bMid.size() > MAX_CELLS) {
            // 块级对照:粗,但确定不会因 O(n×m) 爆内存
            for (String l : aMid) {
                out.add("-" + l);
            }
            for (String l : bMid) {
                out.add("+" + l);
            }
        } else {
            int n = aMid.size();
            int m = bMid.size();
            int[][] dp = new int[n + 1][m + 1];
            for (int i = n - 1; i >= 0; i--) {
                for (int j = m - 1; j >= 0; j--) {
                    dp[i][j] = aMid.get(i).equals(bMid.get(j))
                            ? dp[i + 1][j + 1] + 1
                            : Math.max(dp[i + 1][j], dp[i][j + 1]);
                }
            }
            int i = 0;
            int j = 0;
            while (i < n && j < m) {
                if (aMid.get(i).equals(bMid.get(j))) {
                    out.add(" " + aMid.get(i));
                    i++;
                    j++;
                } else if (dp[i + 1][j] >= dp[i][j + 1]) {
                    out.add("-" + aMid.get(i));
                    i++;
                } else {
                    out.add("+" + bMid.get(j));
                    j++;
                }
            }
            while (i < n) {
                out.add("-" + aMid.get(i++));
            }
            while (j < m) {
                out.add("+" + bMid.get(j++));
            }
        }
        for (int k = a.size() - tail; k < a.size(); k++) {
            out.add(" " + a.get(k));
        }
        return out;
    }

    /**
     * 压缩上下文:只保留改动附近 {@code context} 行,远端的纯上下文折叠成一行省略标记。
     * 不改动任何 +/- 行——摘要会失真,而 diff 的价值就在"改了什么"。
     */
    static List<String> compress(List<String> lines, int context) {
        List<String> out = new ArrayList<>();
        int i = 0;
        while (i < lines.size()) {
            if (!lines.get(i).startsWith(" ")) {
                out.add(lines.get(i++));
                continue;
            }
            int start = i;
            while (i < lines.size() && lines.get(i).startsWith(" ")) {
                i++;
            }
            int run = i - start;
            boolean atHead = start == 0;
            boolean atTail = i == lines.size();
            if (run <= context * 2 + 1) {
                out.addAll(lines.subList(start, i));
                continue;
            }
            if (!atHead) {
                out.addAll(lines.subList(start, start + context));
            }
            out.add(" …(" + (run - (atHead ? 0 : context) - (atTail ? 0 : context)) + " 行未改)");
            if (!atTail) {
                out.addAll(lines.subList(i - context, i));
            }
        }
        return out;
    }

    /** 按行切分(统一换行符,末尾空行不产生伪差异)。 */
    private static List<String> split(String text) {
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
        if (normalized.endsWith("\n")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return List.of(normalized.split("\n", -1));
    }
}
