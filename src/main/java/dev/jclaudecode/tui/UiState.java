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
 * <p><b>锁约定(notes/342 轮16 已修)</b>:worker 写 toolEvents 经 {@link #addToolEvent(String)},
 * 锁 {@code this};主线程渲染在 {@code synchronized(state)}(即同一把锁)下由
 * {@code Layout.compose} 遍历 toolEvents。此前 addToolEvent 锁 toolEvents 实例、
 * 渲染锁 state 实例,两把锁无互斥,并发压测(UiStateConcurrencyTest)复现了
 * {@link java.util.ConcurrentModificationException},已统一锁对象修复并锁定回归。
 * {@link #appendBlock(Block)} 直接改 {@code blocks}(ArrayList)与 {@code scroll},而渲染线程在
 * {@code synchronized(state)} 下遍历 {@code blocks} —— <b>调用方必须持 {@code state} 锁</b>
 * (Fullscreen 的各调用点均已 {@code synchronized (state)};第 17 批把该约定写进方法 Javadoc)。</p>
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

    /**
     * 消息区块的保留上限。
     *
     * <p>见 {@link #appendBlock} 的说明:无上限会让长驻 TUI 把全部历史留驻内存,
     * 且上下文压缩也带不走它。{@value} 个区块足够回看,又让内存有界。
     */
    public static final int MAX_BLOCKS = 200;

    /** 消息区块列表(按产生顺序);worker 写、主线程渲染读。上限 {@link #MAX_BLOCKS}。 */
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
    public String goalStatus = ""; // goal 进度常驻段(notes/351,轮26):如 "goal:PURSUING 3/10",空=无目标

    /**
     * 追加一条工具面板事件(倒序保留最近 50 条)。
     *
     * <p>插在下标 0(倒序)是为了让最新事件显示在面板顶部,用户不必滚动。
     * 保留上限 50 是为了避免长会话里事件无限增长撑爆内存与面板。
     *
     * @param line 事件文本(通常已 stripAnsi)
     *
     * @implNote 锁对象是 {@code this}(UiState 实例),与 {@code Fullscreen} 渲染遍历
     *           {@code toolEvents} 的锁({@code synchronized(state)})一致——
     *           notes/342 轮16 修复:此前锁 {@code toolEvents} 与渲染锁不同,
     *           已用并发压测复现 CME 后统一(UiStateConcurrencyTest 锁定为回归)。
     */
    public void addToolEvent(String line) {
        synchronized (this) {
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
     * <p><b>保留上限 {@value #MAX_BLOCKS} 个区块</b>(审查阶段 2):此前本方法无上限,
     * 而 {@code blocks} 也从不被 clear/remove —— 于是一个长时间不退出的 TUI 会把
     * 全部历史消息留驻内存。更别扭的是<b>上下文压缩本该顺手收掉它却没收</b>:
     * {@code Session.compact()} 会 {@code messages.clear()} 并重写 transcript,
     * {@code Fullscreen.onCompaction} 却只追加一行"已压缩"提示,不动 {@code blocks}。
     * 结果是会话为了省 token 已经扔掉的旧消息,仍被 TUI 全量攥在堆里,而且用户
     * 往上滚动看到的内容与实际会话状态对不上。
     *
     * <p>取值 {@value #MAX_BLOCKS}:足够回看很久以前的内容,又让常驻内存有界
     * (与 {@link #addToolEvent} 的 50 条上限同款做法)。滚动位置由 Layout 钳位,
     * 裁掉最旧的块不会造成越界。
     *
     * @param block 待追加的区块;为 {@code null} 会让列表含 null 元素并在渲染时 NPE
     */
    /**
     * 追加一个消息区块(超过 {@link #MAX_BLOCKS} 时从头部丢弃最旧块),并把 {@code scroll} 置底。
     *
     * <p><b>调用方必须持有 {@code state} 锁</b>({@code synchronized (state)}):本方法直接改
     * {@code blocks}(ArrayList)与 {@code scroll},而渲染线程在 {@code synchronized(state)} 下
     * 由 {@code Layout.compose} 遍历 {@code blocks};不持锁调用会与渲染并发 →
     * {@link java.util.ConcurrentModificationException} / 滚动位错乱。类注释「锁约定」同口径。
     *
     * @param block 待追加的区块(不得为 {@code null})
     */
    public void appendBlock(Block block) {
        blocks.add(block);
        while (blocks.size() > MAX_BLOCKS) {
            blocks.remove(0);
        }
        scroll = Integer.MAX_VALUE; // 追加后默认滚到底
    }
}
