package dev.jclaudecode.tui;

import java.util.ArrayList;
import java.util.List;

/**
 * 全屏 TUI 渲染状态(ADR-008 §2):工作线程投递、主线程快照渲染。
 * 纯数据;区块 = 标题(角色色)+ 若干内容行。
 */
public final class UiState {

    /** 一个消息区块(用户/助手/工具/系统)。 */
    public record Block(String title, String color, List<String> lines) {

        public Block(String title, String color) {
            this(title, color, new ArrayList<>());
        }

        public static Block of(String title, String color, String text) {
            Block block = new Block(title, color);
            block.append(text);
            return block;
        }

        public void append(String text) {
            for (String line : text.split("\n", -1)) {
                lines.add(line);
            }
        }
    }

    public final List<Block> blocks = new ArrayList<>();
    /** 工具面板(SP2b):最近工具事件(倒序渲染,上限 50);Tab 折叠/展开。 */
    public final List<String> toolEvents = new ArrayList<>();
    public boolean panelOpen = true;
    public int scroll;
    public String input = "";
    public int cursor;
    public boolean busy;
    public String model = "";
    public String session = "";
    public String tokenStatus = "";
    public String notice = ""; // 一次性提示(如 /compact 结果),渲染后清空
    public String permissionText = ""; // 权限询问提示(SP2b):渲染在输入行上方,应答后清空

    /** 追加一条工具面板事件(倒序保留最近 50 条)。 */
    public void addToolEvent(String line) {
        synchronized (toolEvents) {
            toolEvents.add(0, line);
            while (toolEvents.size() > 50) {
                toolEvents.remove(toolEvents.size() - 1);
            }
        }
    }

    public void appendBlock(Block block) {
        blocks.add(block);
        scroll = Integer.MAX_VALUE; // 追加后默认滚到底
    }
}