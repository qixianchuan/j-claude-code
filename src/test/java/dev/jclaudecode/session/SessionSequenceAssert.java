package dev.jclaudecode.session;

import dev.jclaudecode.model.ContentBlock;
import dev.jclaudecode.model.Message;
import dev.jclaudecode.model.Role;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * 会话消息序列的<b>不变量断言</b>(round 499)。
 *
 * <p><b>为什么要有它</b>:下面这几条规则只要被破坏一条,请求就会被模型侧拒绝(典型 400),
 * 而且<b>不可恢复</b>——会话从此永久卡死。这类"破坏一次就再也用不了"的规则,
 * 不该只在某一条测试里被顺带检查,也不该在两个测试类里各抄一份(实测两处逐字节相同,
 * 迟早漂移)。集中一处,所有端到端路径共用同一套判据。
 *
 * <p>各条规则的来历:
 * <ol>
 *   <li><b>首条必须是 user</b> —— Anthropic 的硬要求。压缩/回退等"保留尾段"的操作
 *       天然可能让首条落在 assistant 上(审查 §2.5 就是这个;当时只在压缩边界上被守过,
 *       没有作为会话级不变量)。</li>
 *   <li><b>tool_use 必有配对 tool_result</b> —— 否则下一轮请求带着"没有结果的工具调用"
 *       发出去必 400(notes/336)。</li>
 *   <li><b>tool_result 必有配对 tool_use</b> —— 反过来同样非法,通常是回退/软删把调用删了
 *       而结果留下。</li>
 *   <li><b>结果必须紧跟其调用</b> —— 项目的契约是:一批工具结果合并进<b>紧随其后的那一条</b>
 *       user 消息里(notes/463 的注释也这么写)。隔了别的消息就不合协议。</li>
 * </ol>
 *
 * <p><b>用它的人必须自己先被验证</b>:一个"永远通过"的断言等于没有断言。
 * 故 {@code SessionSequenceInvariantTest} 里对每条规则都配了<b>反向用例</b>
 * (构造违规序列 → 断言它必须失败),这才证明它真的在看东西。
 *
 * <p><b>什么时候该调用它(约定)</b>:凡是<b>跑过 {@code AgentLoop.runOnce} 的用例</b>,
 * 都应在断言结果之后补一句 {@code assertLegal(session.messages(), "场景说明")}。
 * 理由是四条不变量里最致命的那条 —— 孤儿 {@code tool_use} —— 正是 notes/336 那个
 * "会话永久 400 且不可重试"故障的成因,而最容易产出孤儿的是**截断/取消类路径**:
 * 预算熔断、max_turns、Ctrl+C、工具阶段取消。这些路径里 assistant 已经带着 tool_use
 * 落盘、却可能没走到写回 tool_result 那一步。
 *
 * <p>现状说明(审查批次 12 提出"仅 3 个用例在用"时统计偏保守):除本类的调用方外,
 * {@code AgentLoopBudgetTest.stopsWithBudgetExceededBeforeExecutingTool} 也用手写断言
 * 覆盖了预算熔断的配对(所以那条路径并非裸奔),而 {@code SessionSequenceInvariantTest}
 * 已对每条规则做了反向验证。缺的是把约定扩散到其余 runOnce 用例 —— 属于
 * {@code docs/code-review-2026-09-30.md} 里登记的后续项,不必一次改完。
 */
public final class SessionSequenceAssert {

    private SessionSequenceAssert() {
    }

    /**
     * 断言消息序列满足全部四条不变量。
     *
     * @param messages 会话消息(可为空;空序列视为合法)
     */
    public static void assertLegal(List<Message> messages) {
        assertLegal(messages, "会话");
    }

    /**
     * 断言消息序列满足全部四条不变量,失败信息带上场景名便于定位。
     *
     * @param messages 会话消息(可为空)
     * @param scenario 场景名(出现在失败信息里)
     */
    public static void assertLegal(List<Message> messages, String scenario) {
        List<Message> msgs = messages == null ? List.of() : messages;
        if (msgs.isEmpty()) {
            return; // 空会话:尚无任何规则可违反
        }

        // 规则 1:首条必须是 user
        if (msgs.get(0).role() != Role.USER) {
            fail(scenario + ": 首条消息必须是 user,实际是 " + msgs.get(0).role()
                    + "(以 assistant 开头的会话每轮都会被模型侧拒绝)");
        }

        // 规则 2/3:调用与结果的配对(双向)
        Map<String, Integer> openCalls = new LinkedHashMap<>();
        List<String> violations = new ArrayList<>();
        for (int i = 0; i < msgs.size(); i++) {
            Message m = msgs.get(i);
            for (ContentBlock b : m.content()) {
                if (b instanceof ContentBlock.ToolUse tu) {
                    openCalls.put(tu.id(), i);
                } else if (b instanceof ContentBlock.ToolResult tr) {
                    if (openCalls.remove(tr.toolUseId()) == null) {
                        violations.add("第 " + i + " 条消息里的 tool_result(" + tr.toolUseId()
                                + ")找不到对应的 tool_use");
                    }
                }
            }
        }
        openCalls.forEach((id, at) -> violations.add(
                "第 " + at + " 条消息里的 tool_use(" + id + ")没有配对 tool_result"));

        // 规则 4:结果必须紧跟其调用(同一批结果合并进紧随的那条 user 消息)
        for (int i = 0; i < msgs.size(); i++) {
            Message m = msgs.get(i);
            if (m.role() != Role.ASSISTANT) {
                continue;
            }
            List<String> callIds = idsOf(m);
            if (callIds.isEmpty()) {
                continue;
            }
            if (i + 1 >= msgs.size()) {
                violations.add("第 " + i + " 条消息的 tool_use 之后没有消息,结果无处安放");
                continue;
            }
            Message next = msgs.get(i + 1);
            if (next.role() != Role.USER) {
                violations.add("第 " + i + " 条消息有 tool_use,但紧随的第 " + (i + 1)
                        + " 条不是 user(实际 " + next.role() + ")");
                continue;
            }
            List<String> resultIds = toolResultIdsOf(next);
            for (String id : callIds) {
                if (!resultIds.contains(id)) {
                    violations.add("tool_use(" + id + ")的结果没有出现在紧随其后的 user 消息里");
                }
            }
        }

        if (!violations.isEmpty()) {
            fail(scenario + ": 会话序列违反不变量 —— " + String.join("; ", violations));
        }
    }

    /** 一条消息里的工具调用 id(只取 tool_use)。 */
    private static List<String> idsOf(Message message) {
        List<String> ids = new ArrayList<>();
        for (ContentBlock b : message.content()) {
            if (b instanceof ContentBlock.ToolUse tu) {
                ids.add(tu.id());
            }
        }
        return ids;
    }

    /** 一条消息里的工具结果 id(只取 tool_result)。 */
    private static List<String> toolResultIdsOf(Message message) {
        List<String> ids = new ArrayList<>();
        for (ContentBlock b : message.content()) {
            if (b instanceof ContentBlock.ToolResult tr) {
                ids.add(tr.toolUseId());
            }
        }
        return ids;
    }
}
