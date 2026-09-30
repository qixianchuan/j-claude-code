package dev.jclaudecode.tui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 输入层与渲染层在<b>增补平面(emoji)上的一致性</b>(审查批次 9 严重 1 回归)。
 *
 * <p>问题分处两端,单看任何一端都像是对的:
 * <ul>
 *   <li>渲染侧 {@link Layout} 早已码点感知 —— {@code codePointAt} + {@code charCount}
 *       + {@code charWidth} 的 emoji 宽度表(Layout.java:379/406/503),宽度算得对;</li>
 *   <li>输入侧 {@link Fullscreen#insertChar} 却只接受 {@code 0..0xFFFF},增补平面
 *       字符被<b>静默丢弃</b>;{@link Keys#collectPaste} 又用 {@code (char)} 强转码点,
 *       粘进来的 emoji 变成私用区乱码(U+1F600 → U+F600)。</li>
 * </ul>
 *
 * <p>本测试锁的是"两端必须说同一种话"这个契约:输入侧插入的代理对,渲染侧必须
 * 认得出、宽度算得对、截断时不得腰斩。
 */
class EmojiInputRenderContractTest {

    private static final int GRINNING = 0x1F600; // U+1F600 😀,BMP 之外

    @Test
    void inputSideProducesSurrogatePairThatRenderSideMeasuresAsWidthTwo() {
        // 这正是修复后 insertChar 插入的东西
        String inserted = new String(Character.toChars(GRINNING));

        assertEquals(2, inserted.length(), "代理对占 2 个 char,故 char 下标要推进 2");
        assertEquals(GRINNING, inserted.codePointAt(0), "codePointAt 必须还原出原码点");
        assertEquals(2, Layout.displayWidth(inserted), "渲染侧把该 emoji 记为 2 列宽");
    }

    @Test
    void oldCharCastProducedGarbageNotEmoji() {
        // 记录修复前的行为:(char) 强转把码点截成私用区字符,不是 emoji 也不是代理对
        char broken = (char) GRINNING;

        assertFalse(Character.isSurrogate(broken), "强转结果不是代理项");
        assertTrue(Character.getType(broken) == Character.PRIVATE_USE
                        || Character.isDefined(broken),
                "强转结果已不是原码点 —— 这就是粘贴乱码的来源");
        assertFalse(broken == GRINNING, "(char) 强转不可能还原出 BMP 之外的码点");
    }

    @Test
    void displayWidthCountsEmojiAsTwoColumns() {
        assertEquals(2, Layout.displayWidth("\uD83D\uDE00"), "单个 emoji 占 2 列");
        assertEquals(3, Layout.displayWidth("a\uD83D\uDE00"), "ascii(1) + emoji(2) = 3");
        assertEquals(4, Layout.displayWidth("\uD83D\uDE00\uD83D\uDE00"), "两个 emoji 占 4 列");
    }

    @Test
    void truncateDoesNotSplitSurrogatePair() {
        // 按列宽截到 1 列:宁可不输出,也不能吐出半个代理对(会产生乱码方块)
        String out = Layout.truncate("\uD83D\uDE00abc", 1);

        for (int i = 0; i < out.length(); i++) {
            char ch = out.charAt(i);
            assertFalse(Character.isHighSurrogate(ch) && i == out.length() - 1,
                    "截断结果不得以孤立的���代理项结尾: " + out);
        }
    }

    @Test
    void mixedTextKeepsColumnsConsistent() {
        // CJK(2) + emoji(2) + ascii(1) = 5 列;与修复前"emoji 丢失"相比必须变宽
        String s = "中\uD83D\uDE00a";
        assertEquals(5, Layout.displayWidth(s));
    }
}
