package dev.jclaudecode.tui;

import java.util.ArrayList;
import java.util.List;

/**
 * 全屏 TUI 渲染状态(ADR-008 §2):工作线程投递、主线程快照渲染。
 * 纯数据;区块 = 标题(角色色)+ 若干内容行。
 *
 * <p><b>并发契约(重要,改动前务必读)</b>。本对象是 worker 线程(跑 {@code AgentLoop})
 * 与主线程(读键 + 渲染)之间唯一的共享可变状态:
 * <ul>
 *   <li><b>worker 线程写</b>:{@code blocks}(经 {@link #appendBlock(Block)} 与
 *       {@code Block.append})、{@code toolEvents}(经 {@link #addToolEvent(String)})、
 *       {@code busy}、{@code tokenStatus}、{@code notice};</li>
 *   <li><b>主线程写</b>:{@code input}、{@code cursor}、{@code scroll}、
 *       {@code panelOpen}、{@code permissionText}、{@code model};</li>
 *   <li><b>主线程读(渲染)</b>:几乎全部字段,由 {@code Layout.compose} 读取。</li>
 * </ul>
 *
 * <p><b>已知隐患(如实记录,未修)</b>:<u>锁对象不一致</u>。
 * <ul>
 *   <li>{@link #addToolEvent(String)} 锁的是 {@link #toolEvents} 这个 List 实例
 *       ({@code synchronized (toolEvents)});</li>
 *   <li>而 {@code Fullscreen} 渲染时锁的是 {@code state} 这个 UiState 实例
 *       ({@code synchronized (state)}),{@code Layout.compose} 就在该临界区内读
 *       {@code toolEvents}。</li>
 * </ul>
 * 两把锁不同,因此"渲染遍历 toolEvents"与"worker 插入 toolEvents"之间没有互斥,
 * 理论上存在 {@link java.util.ConcurrentModificationException} 或读到撕裂状态的风险
 * (实践中发生概率低,因为事件插入是瞬时的、渲染是周期性的)。
 * 真正安全的修法是统一锁对象——要么都锁 {@code state},要么把 {@code toolEvents}
 * 换成并发容器(如 {@code CopyOnWriteArrayList})或不可变快照发布。
 * 未修的原因是这属于并发语义改动,需要连同 {@code Fullscreen} 的临界区一起调整并压测。
 *
 * <p><b>其它约定</b>:字段全部是 public 可变字段而非 getter/setter,因为这是
 * "渲染快照"式的内部数据结构,细粒度封装会带来大量样板代码却挡不住任何真正的并发问题。
 * {@code notice} 与 {@code permissionText} 是一次性提示,渲染/应答后由调用方清空。
 *
 * <p><b>协作方</b>:{@code Fullscreen}(持锁写入并渲染)、{@link Layout}(纯函数读取快照)。
 */
public final class UiState {

    /**
     * 一个消息区块(用户/助手/工具/系统)。
     *
     * <p><b>并发</b>:{@link #lines} 是可变 List,{@link #append(String)} 由 worker 线程调用,
     * 而渲染在主线程读取。调用方({@code Fullscreen})在两处都用
     * {@code synchronized (state)} 保护,因此走 {@code Fullscreen} 的路径是安全的;
     * 直接多线程操作本对象仍需外部同步。
     *
     * @param title 区块标题(渲染时按标题判角色色:"你" 用用户色,其余用助手色)
     * @param color 区块颜色(历史字段;当前渲染以 {@link Palette} 取色为准)
     * @param lines 内容行(逐行,已按 {@code \n} 拆开)
     */
    public record Block(String title, String color, List<String> lines) {

        /**
         * 构造一个内容为空的区块。
         *
         * @param title 区块标题
         * @param color 区块颜色
         */
        public Block(String title, String color) {
            this(title, color, new ArrayList<>());
        }

        /**
         * 构造一个内容为单段文本的区块(按 {@code \n} 拆行)。
         *
         * @param title 区块标题
         * @param color 区块颜色
         * @param text  初始文本;按 {@code \n} 拆行追加
         * @return 已填入初始内容的区块
         */
        public static Block of(String title, String color, String text) {
            Block block = new Block(title, color);
            block.append(text);
            return block;
        }

        /**
         * 追加一段文本(按 {@code \n} 拆行)。
         *
         * @param text 文本;为 {@code null} 会抛 {@link NullPointerException}
         */
        public void append(String text) {
            for (String line : text.split("\n", -1)) {
                lines.add(line);
            }
        }
    }

    /** 消息区块列表(按产生顺序);worker 写、主线程渲染读。 */
    public final List<Block> blocks = new ArrayList<>();
    /** 工具面板(SP2b):最近工具事件(倒序渲染,上限 50);Tab 折叠/展开。 */
    public final List<String> toolEvents = new ArrayList<>();
    /** 工具面板是否展开(主线程写;折叠或事件为空时面板不占行)。 */
    public boolean panelOpen = true;
    /** 消息区滚动偏移(单位:行);{@link Integer#MAX_VALUE} 为"滚到底"哨兵。 */
    public int scroll;
    /** 当前输入行文本(主线程写)。 */
    public String input = "";
    /** 输入光标在 {@link #input} 中的下标(主线程写)。 */
    public int cursor;
    /** 是否有任务在跑(worker 置位);为 true 时输入类按键被忽略。 */
    public boolean busy;
    /** 状态栏显示的模型名(主线程写)。 */
    public String model = "";
    /** 状态栏显示的会话短标签(主线程写)。 */
    public String session = "";
    /** 状态栏显示的 token 用量(worker 写)。 */
    public String tokenStatus = "";
    public long toolDurationMs; // 最近工具耗时(毫秒,0=无调用;notes/54 D3)
    public int messageCount; // 会话消息数(notes/55 D1):worker 每轮更新
    public int compactionCount; // 压缩次数(notes/55 D1):worker 每轮更新
    public String notice = ""; // 一次性提示(如 /compact 结果),渲染后清空
    public String permissionText = ""; // 权限询问提示(SP2b):渲染在输入行上方,应答后清空

    /**
     * 追加一条工具面板事件(倒序保留最近 50 条)。
     *
     * <p>插在下标 0(倒序)是为了让最新事件显示在面板顶部,用户不必滚动。
     * 保留上限 50 是为了避免长会话里事件无限增长撑爆内存与面板。
     *
     * @param line 事件文本(通常已 stripAnsi)
     *
     * @implNote 本方法锁 {@link #toolEvents},而 {@code Fullscreen} 渲染时锁 {@code state},
     *           二者不是同一把锁——存在已知竞态隐患,详见类注释"已知隐患"。
     */
    public void addToolEvent(String line) {
        synchronized (toolEvents) {
            toolEvents.add(0, line);
            while (toolEvents.size() > 50) {
                toolEvents.remove(toolEvents.size() - 1);
            }
        }
    }

    /**
     * 追加一个消息区块,并把滚动位置置为"滚到底"。
     *
     * <p>这里用 {@link Integer#MAX_VALUE} 而不是"总行数",是因为追加时无法(也不应)
     * 预知终端高度与折行后的总行数;真正的钳位由
     * {@link Layout#compose(int, int, UiState, boolean, Palette)} 在拿到 height 后完成。
     *
     * @param block 待追加的区块;为 {@code null} 会让列表含 null 元素并在渲染时 NPE
     */
    public void appendBlock(Block block) {
        blocks.add(block);
        scroll = Integer.MAX_VALUE; // 追加后默认滚到底
    }
}
