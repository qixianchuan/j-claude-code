package dev.jclaudecode.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 任务清单存储(notes/372,阶段十 G58;学自 Claude Code 的任务清单工具):
 * 长任务的进度外置成结构化清单,模型跨轮次可见、可更新——防"做着做着忘了还有一步"。
 *
 * <p><b>存储</b>:单个 JSON 文件 {@code <cwd>/.jclaudecode/todos.json}(数组),
 * 项目级共享;与 checkpoints 同目录家族,gitignore 由用户决定(清单里可能有任务描述)。
 *
 * <p><b>状态机</b>:pending → in_progress → completed;不做 blocked 等富状态
 * ——三态够表达"待做/在做/做完",多的状态模型反而不会用。
 *
 * <p><b>并发</b>:TodoTool 是写工具,AgentLoop 串行执行;但 TUI 的 /todo 查询
 * 与工具执行可能并发,故方法级 synchronized(文件小,锁开销可忽略)。
 */
public final class TodoStore {

    /** 任务的三态。 */
    public enum Status {
        PENDING("pending"), IN_PROGRESS("in_progress"), COMPLETED("completed");

        public final String wire;

        Status(String wire) {
            this.wire = wire;
        }

        static Status of(String raw) {
            for (Status s : values()) {
                if (s.wire.equals(raw)) {
                    return s;
                }
            }
            return null;
        }
    }

    /** 单条任务。 */
    public record Todo(int id, String text, Status status) {
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String FILE_NAME = "todos.json";
    /** 单条任务文本上限:清单是给模型扫一眼的,一条任务不该是一篇作文。 */
    public static final int MAX_TEXT_CHARS = 500;
    /** 清单容量上限:超过就该拆任务/清完成项,而不是无限堆积。 */
    public static final int MAX_ITEMS = 50;

    private final Path file;

    /** @param cwd 项目工作目录 */
    public TodoStore(Path cwd) {
        this.file = dev.jclaudecode.JccPaths.projectAssetDir(cwd).resolve(FILE_NAME);
    }

    /**
     * 新增任务(置 pending);返回分配的 id。文本超限截断。
     *
     * <p><b>容量上限(R498)</b>:{@link #MAX_ITEMS} 此前只有常量与注释、<b>没有任何地方消费它</b>
     * —— 注释写着"超过就该拆任务/清完成项",代码却不设防,属于"文档说的和代码做的不一样"。
     * 这里把它变成真护栏:满了就<b>明确拒绝</b>并给出可执行的下一步,而不是无限堆积
     * (清单会被注入给模型看,越长越占上下文)。
     *
     * <p>刻意<b>不做静默丢弃最旧条目</b>:那种"看起来加成功、其实挤掉了别的任务"的
     * 失败方式比直接报错难查得多。
     *
     * @param text 任务文本(超 {@link #MAX_TEXT_CHARS} 截断)
     * @return 分配的 id
     * @throws IOException 清单已满({@link #MAX_ITEMS})或落盘失败
     */
    public synchronized int add(String text) throws IOException {
        List<Todo> todos = readAll();
        if (todos.size() >= MAX_ITEMS) {
            throw new IOException("任务清单已满(" + MAX_ITEMS + " 项上限):"
                    + "请先完成或删除已完成项,或把大任务拆成更少的条目,再新增。");
        }
        int id = todos.stream().mapToInt(Todo::id).max().orElse(0) + 1;
        todos.add(new Todo(id, clip(text), Status.PENDING));
        writeAll(todos);
        return id;
    }

    /** 更新状态/文本;任一参数为 null 表示不修改该字段。找不到 id 返回 false。 */
    public synchronized boolean update(int id, Status status, String text) throws IOException {
        List<Todo> todos = readAll();
        for (int i = 0; i < todos.size(); i++) {
            Todo t = todos.get(i);
            if (t.id() == id) {
                todos.set(i, new Todo(id,
                        text == null ? t.text() : clip(text),
                        status == null ? t.status() : status));
                writeAll(todos);
                return true;
            }
        }
        return false;
    }

    /** 删除任务;返回是否删除了条目。 */
    public synchronized boolean remove(int id) throws IOException {
        List<Todo> todos = readAll();
        boolean removed = todos.removeIf(t -> t.id() == id);
        if (removed) {
            writeAll(todos);
        }
        return removed;
    }

    /** 全量清单(按 id 升序)。 */
    public synchronized List<Todo> list() throws IOException {
        return readAll();
    }

    /** 人类可读清单(供 /todo 与工具结果);空清单给出提示文案。 */
    public synchronized String render() throws IOException {
        List<Todo> todos = readAll();
        if (todos.isEmpty()) {
            return "(任务清单为空;模型可用 Todo 工具把长任务拆成条目)";
        }
        StringBuilder sb = new StringBuilder("任务清单:");
        for (Todo t : todos) {
            sb.append('\n').append("  #").append(t.id()).append(' ')
                    .append(mark(t.status())).append(' ').append(t.text());
        }
        long done = todos.stream().filter(t -> t.status() == Status.COMPLETED).count();
        sb.append('\n').append("共 ").append(todos.size()).append(" 项,已完成 ").append(done);
        return sb.toString();
    }

    private static String mark(Status status) {
        return switch (status) {
            case PENDING -> "[ ]";
            case IN_PROGRESS -> "[~]";
            case COMPLETED -> "[x]";
        };
    }

    private static String clip(String text) {
        String stripped = text == null ? "" : text.strip();
        return stripped.length() <= MAX_TEXT_CHARS ? stripped
                : TruncateService.safeCut(stripped, MAX_TEXT_CHARS) + "…";
    }

    private List<Todo> readAll() {
        if (!Files.isRegularFile(file)) {
            return new ArrayList<>();
        }
        try {
            JsonNode root = MAPPER.readTree(Files.readString(file, StandardCharsets.UTF_8));
            List<Todo> result = new ArrayList<>();
            // R542(P2-5)：R508 只把“解析失败”归入损坏，但“合法而异形”同样不能静默丢弃：
            // 空文件/被编辑器或 git checkout 写成对象时，旧实现直接返回空清单且**不留副本**，
            // 而下一次写入就是 writeAll 覆盖全文件 —— 用户清单无声消失。
            if (!root.isArray()) {
                quarantineCorrupt(new IOException("清单不是数组（实际是 " + root.getNodeType() + "）"));
                return new ArrayList<>();
            }
            int dropped = 0;
            for (JsonNode node : root) {
                Status status = Status.of(node.path("status").asText(""));
                if (status != null && node.path("text").isTextual()) {
                    result.add(new Todo(node.path("id").asInt(), node.path("text").asText(), status));
                } else {
                    dropped++;
                }
            }
            if (dropped > 0) {
                // 条目级异形：保留副本并告警（不静默抹掉）；仍返回可用部分
                System.err.println("[警告] 任务清单有 " + dropped
                        + " 条无法识别（status 不合法或 text 非文本），已跳过并保留副本以防误删");
                quarantineCopy();
            }
            return result;
        } catch (IOException e) {
            // R508(审查 §3.4):解析失败不能静默当空 —— 下一次 add 会用新内容覆盖整个文件,
            // 把用户此前的清单彻底抹掉。这里先把损坏文件挪到 <file>.corrupt 保留一份,
            // 再按空清单继续(用户可自行从 .corrupt 恢复)。
            quarantineCorrupt(e);
            return new ArrayList<>();
        }
    }

    /** 异形但可解析的清单：复制一份为 {@code .corrupt} 保留原件（下一次 writeAll 会覆盖它）。 */
    private void quarantineCopy() {
        try {
            Files.copy(file, corruptFile(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) {
            // 副本存不下不阻断主流程（已告警）
        }
    }

    /** 损坏副本路径：移动与复制共用一个出口，避免两处各拼一次后缀。 */
    private Path corruptFile() {
        return file.resolveSibling(file.getFileName() + ".corrupt");
    }

    /** 见 {@link #readAll} 的说明:把无法解析的清单文件保留为 {@code .corrupt} 再重置。 */
    private void quarantineCorrupt(IOException cause) {
        Path corrupt = corruptFile();
        try {
            Files.move(file, corrupt, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            System.err.println("[警告] 任务清单解析失败,已保留损坏副本并重置: " + file
                    + " -> " + corrupt + " (" + cause.getMessage() + ")");
        } catch (IOException moveFailed) {
            System.err.println("[警告] 任务清单解析失败,按空清单继续(保留副本亦失败): " + file
                    + " (" + cause.getMessage() + ")");
        }
    }

    private void writeAll(List<Todo> todos) throws IOException {
        Files.createDirectories(file.getParent());
        ArrayNode array = MAPPER.createArrayNode();
        for (Todo t : todos) {
            ObjectNode node = array.addObject();
            node.put("id", t.id());
            node.put("text", t.text());
            node.put("status", t.status().wire);
        }
        // R508(审查 §3.4):原子写 —— 原地截断若中途失败会留下坏 JSON,而 readAll 会把坏文件
        // 当空清单,下一次写入即抹掉用户此前的全部条目。
        // R542(P2-3)：改走 PathSafety.atomicReplace —— 旧写法用固定 {@code <目标>.tmp}，而
        // PathSafety.uniqueTempSibling 的 Javadoc 逐字写的就是这个坑；Cli 里 TodoTool 与 /todo
        // 各自 new 了一个 TodoStore（synchronized 只是实例级），跨进程更常见。
        PathSafety.atomicReplace(file, MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(array));
    }
}
