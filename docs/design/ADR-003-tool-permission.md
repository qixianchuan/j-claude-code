# ADR-003:工具框架与权限门(Tool Framework & Permission Gate)

> 状态:已接受(权限规则文件 + 工具内 ask 已实现,2026-09-06 round 10;plan mode 决策 round 25)
> 关联需求:SRS FR-10~17(工具)、FR-20~23(权限)
> 依据:notes/02 §D(Tool 接口形状与 Edit/Bash 契约)、notes/04(权限官方口径)、notes/13(规则文件与工具内 ask)、notes/25(plan mode)

## 背景

v0.1 工具集已确认:**Bash/Read/Edit/Write/Glob/Grep 全 P0**;权限默认
"只读自动、写与命令逐条问"(FR-20);工具契约要带能力标记(FR-15),跨平台一等公民(NFR-1)。

## 决策

### 1. 工具的两层形状
- **契约层 `ToolSpec`**(发给模型,Provider 中立):`name` / `description` / `parameters`
  (JSON Schema)/ `readOnly` / `destructive`。由 Java 工具实现声明式生成,不手写 JSON(FR-15)。
- **执行层 `Tool` 接口**:
```java
interface Tool {
    ToolSpec spec();
    ToolResult invoke(ToolContext ctx, JsonNode input) throws ToolException;
}
// ToolContext: cwd、PermissionGate、输出上限、取消信号(Ctrl+C → InterruptedException)
```
- 只读/破坏性标记是 schema 一部分(权限与未来并行调度都读它),不做散落的 if(notes/02 §D)。

### 2. 权限门:确定性决策顺序(参考 notes/04 官方口径,简化到 v0.1 可验)
1. 规则表(deny → ask → allow;v0.1 只实现 `allow`/`deny` 精确或前缀规则,如 `Bash(npm run *)`);
2. **只读免问**:工具级只读(Read/Grep/Glob 且路径在 cwd 内)+ 命令级内置只读清单
   (`ls cat pwd head tail grep wc which diff stat` 及只读 git 子命令,notes/04 §4-1);

   > **R548 修订(实现为准)**:上面这份清单是 v0.1 的原始设计。审查 round 28 起已
   > 移除 `echo`/`find`/`cd`/`du`(`echo x > f`、`find . -delete` 都是写操作),
   > `git` 改为**子命令白名单**(`status|log|diff|show|ls-files|rev-parse|describe|blame`),
   > 并新增两道判据:① 整串扫描危险标记(`>` `<` `|` `&` `;` `$(` 反引号 换行
   > `-delete` `-exec` `-ok`);② 引号/变量展开/敏感路径段/真实路径越界(含 junction)
   > 一律降级需确认。**唯一真相源见 `tool/PermissionGate.java` 的常量与类注释**,
   > 本节仅保留设计意图 —— 具体条目以代码为准。
   >
   > R548 另修:只读豁免此前按空白切 token 后**整体跳过以 `-` 开头的 token**,
   > 而大量只读命令把路径放在选项值里(`diff --from-file=<路径>`、`grep --file=<路径>`),
   > 于是"词法黑名单 + 文件系统补集"两道防线同时失效 —— 已改为先剥 `=` 右侧与
   > 短选项粘连值再判(见 `PermissionGate.pathCandidatesOf`)。
3. **目录检查**:文件类工具路径默认须解析到 cwd 内;目录外一律拒绝(FR-22),报错提示;
4. 解析不了 / 超长(>10k 字符)命令 → 直接询问(官方同款兜底);
5. 询问 UI 选项:允许一次 / 允许本次会话 / 拒绝;**"命令永久允许"存项目级设置文件为 P2**(FR-23),
   v0.1 只实现前两者 + 拒绝,拒绝以 `is_error` tool_result 回给模型(FR-21);
6. `--dangerously-skip-permissions`:跳过 1-4,显著警告(NFR-3)。

### 3. 内置工具契约(v0.1)
- **Read**:参数 `file_path`(+`offset/limit` 行窗,P1);输出带行号可选;单文件超 1 MiB 提示截断;
  读取成功记入会话 `readFileState`(name→mtime/size),供 Edit 用。
- **Edit**:`file_path`/`old_string`/`new_string`/`replace_all?`;
  校验链(notes/02 §D):new≠old → 文件在 readFileState(未读先报"请先 Read")→ **mtime 比对**(读后被改→拒绝)
  → old_string 唯一(除非 replace_all)且存在 → 写入并更新 readFileState。
- **Write**:`file_path`/`content`;父目录自动建?否(默认拒绝越界);覆盖既有文件走权限问询。
- **Bash**:`command`/`timeout?`/`description?`;
  - 每命令独立进程(ProcessBuilder);执行器抽象 `ShellRunner`:POSIX `sh -lc`,Windows `powershell -NoProfile -Command`(跨平台,NFR-1;差异写进帮助文案);
  - **cwd 状态**:主会话 `cd` 在项目目录内延续;出界 → 重置项目根并在结果注明(notes/04 §3);
  - env 快照自父进程(export 不跨命令,天然满足);默认超时 120s(可传参覆盖);
  - 输出上限默认 30k 字符,超出截断并标注 `[truncated]`,不硬塞上下文(FR-17);
  - 结果 `{stdout,stderr,exitCode,truncated,cwdReset?}`。
- **Glob/Grep**:`path/pattern`;Grep 返回 文件名:行号:行 上限条数;v0.1 实现基于 JDK 的目录遍历 + 正则。

### 4. 与 loop / Provider 的关系
- loop 只认 `ToolSpec[] → invoke(ctx, input)`;Provider 只把 `ToolSpec` 序列化成各家工具定义;
  tool_use 输入(JsonNode)按 ToolSpec 的 JSON Schema 由模型给出,执行层直接消费。

## 备选与理由
- **先做工具后做权限门**(分两步):工具与权限耦合(哪些只读免问),分开会返工 → 一起进 v0.1。
- **v0.1 全串行执行**(FR-16 P1 并行):正确性优先,标记已留,后续改调度不动工具契约。


> **2026-09-06 round 10 更新**:决策 2 中"命令永久允许为 P2"已落地(notes/13):
> 设置分层(全局 `~/.jcc/settings.json` → 项目 `<cwd>/.jcc/settings.json`,列表合并、deny 优先)、
> 会话记忆(PermissionGate 内存 `Tool(exact)`)、交互决策枚举(允许一次/本次会话/永久允许/拒绝,
> 永久仅 Bash)、工具内 ask(ToolContext.PermissionAsker 真实现,Read 越界动态询问)。

> **2026-09-06 round 25 plan mode 决策(notes/25 D1~D6)**:plan mode = 权限模式而非独立 loop。
> ① PermissionGate 增 `planMode` 布尔;裁决树插 2.5 步:plan 下非只读工具(Edit/Write/Bash 写命令)
> → DENIED(is_error 回模型提示"plan 模式禁止修改"),只读照常 —— 与官方"读/探索但不改源码"一致;
> ② 进入方式:`/plan` 斜杠命令 + `--plan` 启动旗标(等效官方 --permission-mode plan);
> ③ 计划呈现 = 模型最终文本回复,end_turn 后交互层询问三选一(批准执行 / 继续规划 / 继续聊);
> ④ 批准 → 自动退出 plan 模式,后续轮正常写;⑤ headless(-p)不引入 plan(CI 语义保持直行);
> ⑥ plan 与 bypass 互斥(bypass 时 plan 不生效)。不做:classifier 自动批准探索命令
> (免问集 = 现有内置只读命令,与 normal 一致)。
## 后果与开放问题
- 5 个工具 + 权限门是 v0.1 代码大头;每个工具的可测点都纯本地(无网络),便于单测。
- 官方 tools-reference 的参数级精确限制(如 Edit 单文件 1GiB 等)在实现时对照补齐(见 §5 待补输入)。
- Windows 下 `powershell` 与 POSIX `sh` 对同一命令串的兼容差异,通过冒烟测试用例暴露并固化。
