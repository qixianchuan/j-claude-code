# 382 - 命令占位符与 UserPromptSubmit(轮 R445)

> 阶段十一 G69 + G70。

## 1. G69:自定义命令的 `$ARGUMENTS` / `$1..$9`

### 旧行为

`commands/<名>.md` 的正文被原样取用,`/<名> args` 里的 args **拼在正文尾部**:

```
<正文>
<空行>
args
```

问题是模板没法"编排参数"——想写"审查 $1 的边界条件"做不到,只能写"审查下面的文件",
把参数堆在末尾。

### 新行为

正文含占位符时走替换:

| 写法 | 含义 |
|---|---|
| `$ARGUMENTS` | 全部参数原文 |
| `$1` … `$9` | 按空白分词后的第 n 个;缺位替换为**空串** |

**三条刻意的设计**:

1. **没有占位符 → 行为逐字不变**。旧模板(参数拼尾巴)是既有用户的实际用法,
   一律改成分词替换会让它们的语义静默变化。所以只在 `hasPlaceholder(body)` 为真时才介入。
2. **替换顺序:$1..$9 先,`$ARGUMENTS` 后**。反过来的话,用户参数里出现的 `$1`
   字面量会被二次替换,把参数内容改烂。测试 `substituteDoesNotReprocessDollarSignsInsideArguments`
   守着这条。
3. **缺位替换成空串,不留字面量**。否则 `$2` 会原样漏给模型,变成"模板泄露"。

`hasPlaceholder` 单独抽出来做判定,是为了避免"正文里恰好有 `5$` 或 `$(pwd)`"这种
普通文本误入替换分支。

## 2. G70:UserPromptSubmit hook

### 事件集补齐

阶段十的 hooks 只有三个事件(`PreToolUse` / `PostToolUse` / `Stop`),
`UserPromptSubmit` 当时被裁掉,理由是"唯一在 UI 层的事件,REPL/TUI 双入口会造第二口径"。
本轮补上,因为**口径问题已经用另一个办法解决了**:

> 把"输入装配"这条链在两端保持同形——`自定义命令展开 → @文件展开 → UserPromptSubmit → 交给 loop`,
> 顺序写死在两端各自的输入处理里,事件本身只有一份实现(`Hooks.onUserPromptSubmit`)。

裁剪的理由消失,条目就该落地——而不是永远留在候选池里。

### 语义

| 退出码 | 含义 |
|---|---|
| 0 | 放行;stdout 非空 → 作为**附加上下文**拼在用户输入之后 |
| 2 | **拒绝**本次输入,stderr 首行作为理由给用户看(不发给模型) |
| 其它 | 告警后放行(与 PreToolUse 同口径,不让 hook 的 bug 卡死会话) |

**待确认的一点**:原计划写的是"stdout 可替换输入(裁剪/改写)",实际实现成**追加**。
理由是安全性:替换语义下,一个只打印一行提示的脚本会把用户的原话整段吞掉;
追加最坏只是多一段噪声。要"改写"的场景应当用 exit 2 拒绝并说明理由,让用户自己改——
这也是 Claude Code 的选择。**此处偏离原计划文本,以此笔记为准。**

### matcher 不参与

`UserPromptSubmit` 没有"哪个工具"可匹配,所有规则都执行。测试里专门用一条
`matcher: "Read"` 的规则验证"照样执行"——与 `PreToolUse` 的 matcher 语义明确不同,
不写清楚最容易被误当成 bug。

### 与权限门的关系

和 `PreToolUse` 一样:UserPromptSubmit **只能拒绝,不能放行**——
它拦在输入进入循环之前,不参与权限裁决,因此不可能成为绕过权限门的手段。

## 3. 兼容性处理

`HooksSettings` 从三字段变四字段。为了不让既有调用点(尤其 7 处测试构造)全部改写,
保留了一个**三参构造**,把第四个事件默认置空:

```java
public HooksSettings(List<HookRule> preToolUse, List<HookRule> postToolUse, List<HookRule> stop) {
    this(preToolUse, postToolUse, stop, new ArrayList<>());
}
```

这不是"为兼容而兼容":只想配前三个事件本来就是常见写法,
让调用方为此写一串 `new ArrayList<>()` 是纯噪声。

## 4. TUI 侧的一处行为选择

TUI 的 hook 检查放在 `submit()`(输入提交阶段),没放在 `startWorker`(worker 线程):

- `submit()` 在主线程,被拒绝时能直接写 `state.notice` 并**不起 worker**——
  输入没进模型,不产生任何会话记录、不占线程;
- 若放在 worker 里,被拒的输入会先落成一条用户区块,再被告知"没生效",体验更差。

## 5. 验证

- `SkillsTest` +4:替换(全量 + 定位参数)、缺位空串、**参数内的 `$1` 不被二次替换**、
  `hasPlaceholder` 区分普通 `$`
- `HooksTest` +3:exit 2 拒绝(stdin 带输入原文 + 事件名)、exit 0 且 stdout 附加到上下文、
  matcher 不参与 + 未配置时零进程
- 全量测试见 notes/387 收官统计
