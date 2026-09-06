package dev.jclaudecode.tool;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 权限门(ADR-003 / notes/13):确定性的裁决顺序,不散落 if。
 *
 * 裁决顺序(v0.2,官方口径见 notes/04,持久化见 notes/13):
 *   1. deny 规则命中(settings 文件 + 内存)→ DENIED;
 *   2. bypassAll(--dangerously-skip-permissions)→ ALLOWED(由 CLI 层负责显著警告,NFR-3);
 *   3. 工具级只读且路径在 cwd 内 → ALLOWED;
 *   4. Bash 命令落在内置只读命令集(首词匹配)→ ALLOWED;
 *   5. allow 规则命中(settings 文件 + 会话记忆)→ ALLOWED;
 *   6. 其余 → ASK(由交互层弹"允许一次 / 本次会话 / 永久[仅Bash] / 拒绝")。
 *
 * 规则形态:`Tool` | `Tool(exact)` | `Tool(prefix *)`(FR-23 简化版);
 * 复合命令拆分、wrapper 剥离、参数级规则等官方细节暂不实现(记录于 ADR-003 开放问题)。
 */
public final class PermissionGate {

    /** 工具内置只读命令清单(notes/04 §4-1):首词匹配,不解析参数(简化版,文档注明)。 */
    private static final Set<String> READ_ONLY_COMMANDS =
            Set.of("ls", "cat", "echo", "pwd", "head", "tail", "grep", "find", "wc",
                    "which", "diff", "stat", "du", "cd", "git");

    public enum Verdict {
        ALLOWED,
        DENIED,
        ASK
    }

    /** 需要执行前询问的候选(供交互层使用)。 */
    public record Request(String toolName, String description, JsonArgument input) {
    }

    // 简化占位:保持构造简单,规则以字符串承载
    public record JsonArgument(Object value) {
    }

    private final List<String> denyRules = new ArrayList<>();
    private final List<String> allowRules = new ArrayList<>();
    /** "本次会话允许"记忆(FR-20/notes/13 D4):Tool(exact) 形态,仅内存,不落盘。 */
    private final Set<String> sessionAllows = new HashSet<>();
    private boolean bypassAll;
    /** plan 模式(ADR-003 round 25 / notes/25 D1):非只读工具一律拒绝,只读照常。 */
    private boolean planMode;

    public PermissionGate() {
    }

    /** 从设置文件合并结果构造(settings 层,notes/13 D1)。 */
    public PermissionGate(List<String> allowRules, List<String> denyRules) {
        if (allowRules != null) {
            this.allowRules.addAll(allowRules);
        }
        if (denyRules != null) {
            this.denyRules.addAll(denyRules);
        }
    }

    public static PermissionGate defaults() {
        return new PermissionGate();
    }

    public void addDenyRule(String rule) {
        denyRules.add(rule);
    }

    public void addAllowRule(String rule) {
        allowRules.add(rule);
    }

    /** "本次会话允许":以 Tool(exact) 规则入内存(无副作用,进程结束即失效)。 */
    public void allowForSession(String rule) {
        sessionAllows.add(rule);
    }

    public void setBypassAll(boolean bypass) {
        this.bypassAll = bypass;
    }

    public boolean isPlanMode() {
        return planMode;
    }

    /** 进入/退出 plan 模式(ADR-003 round 25:plan 与 bypass 互斥,D6)。 */
    public void setPlanMode(boolean plan) {
        this.planMode = plan;
    }

    /**
     * 裁决一次工具调用。
     *
     * @param toolName     工具名(Bash/Read/...)
     * @param primaryValue 规则匹配用主值:Bash 为命令串,文件工具为 file_path;其余可为 null
     * @param toolReadOnly 工具是否只读(spec().readOnly())
     * @param insideCwd    文件操作是否在 cwd 内(目录外读取不自动放行;由调用方/工具判定真值)
     */
    public Verdict check(String toolName, String primaryValue, boolean toolReadOnly, boolean insideCwd) {
        if (matchesAny(denyRules, toolName, primaryValue)) {
            return Verdict.DENIED;
        }
        if (bypassAll) {
            return Verdict.ALLOWED;
        }
        // ADR-003 round 25 step 2.5:plan 模式只允许探索(只读工具 + Bash 只读命令),
        // 写工具/写命令一律拒绝("规划不落盘");只读豁免在 plan 块内自含
        if (planMode) {
            boolean readOnlyTool = toolReadOnly && insideCwd;
            boolean readOnlyCommand = toolName.equals("Bash") && primaryValue != null && isReadOnlyCommand(primaryValue);
            if (!readOnlyTool && !readOnlyCommand) {
                return Verdict.DENIED;
            }
        }
        if (toolReadOnly && insideCwd) {
            return Verdict.ALLOWED;
        }
        if (toolName.equals("Bash") && primaryValue != null && isReadOnlyCommand(primaryValue)) {
            return Verdict.ALLOWED;
        }
        if (matchesAny(allowRules, toolName, primaryValue) || matchesIn(sessionAllows, toolName, primaryValue)) {
            return Verdict.ALLOWED;
        }
        return Verdict.ASK;
    }

    /** 内置只读命令集判定(简化:取首词)。 */
    public static boolean isReadOnlyCommand(String command) {
        String trimmed = command.strip();
        if (trimmed.isEmpty()) {
            return false;
        }
        // 仅当命令不以重定向/管道/连接符开头时取首词
        if (trimmed.startsWith(">") || trimmed.startsWith("|") || trimmed.startsWith("&")) {
            return false;
        }
        String first = trimmed.split("\\s+", 2)[0];
        return READ_ONLY_COMMANDS.contains(first);
    }

    private static boolean matchesAny(List<String> rules, String toolName, String primaryValue) {
        for (String rule : rules) {
            if (matchRule(rule, toolName, primaryValue)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesIn(Set<String> rules, String toolName, String primaryValue) {
        for (String rule : rules) {
            if (matchRule(rule, toolName, primaryValue)) {
                return true;
            }
        }
        return false;
    }

    /** 规则形态:`Tool` | `Tool(exact)` | `Tool(prefix *)`。 */
    static boolean matchRule(String rule, String toolName, String primaryValue) {
        if (rule == null || rule.isBlank()) {
            return false;
        }
        int paren = rule.indexOf('(');
        if (paren < 0) {
            return rule.strip().equals(toolName);
        }
        if (!rule.substring(0, paren).strip().equals(toolName)) {
            return false;
        }
        if (primaryValue == null) {
            return false;
        }
        String spec = rule.substring(paren + 1, rule.lastIndexOf(')'));
        if (spec.endsWith("*")) {
            String prefix = spec.substring(0, spec.length() - 1);
            return primaryValue.startsWith(prefix);
        }
        return primaryValue.equals(spec);
    }
}