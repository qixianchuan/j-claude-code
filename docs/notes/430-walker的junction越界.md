# 430 · walker 的 junction 越界:round 490 的符号链接防线对 Windows 联接失效

> 2026-10-05 · 分期分批 code review 第 2 批(文件编辑面)的 P1,已修(R521)。
> 本轮同时覆盖第 3~6 批 review(loop+llm / mcp / cli+tui+session / 其余 tool)的结论,见文末。

## 现象:jshell 实证

round 490 给 Grep/Glob 加了 `!Files.isSymbolicLink(p)` 过滤,防"cwd 内符号链接把区外
文件喂给模型"。但 Windows junction(联接)不走这条防线:

```
WALK:  | isSymlink=false
WALK: link | isSymlink=false        ← junction 本体:isSymbolicLink 返回 false!
WALK: link\leaked.txt | isSymlink=false
```

两个 Java 行为的叠加:

1. `Files.walk`(不带 FOLLOW_LINKS)会**下钻 junction**——junction 在 NOFOLLOW 语义下
   仍是目录(`isDirectory(NOFOLLOW_LINKS)=true`);
2. `Files.isSymbolicLink` 对 junction 返回 **false**——它只认
   `IO_REPARSE_TAG_SYMLINK`,junction 是 `IO_REPARSE_TAG_MOUNT_POINT`。

于是 cwd 内一个 `mklink /J link C:\Users\<user>` 即可让 Grep/Glob 把区外文件当普通文件
读出、免确认喂给模型;RepoMap 更是连符号链接文件都不过滤(visitFile 收到链接文件,
extractSymbols 读内容时穿过链接)。威胁模型与 round 490 相同:恶意仓库 / 提示注入,
且本产品主力平台就是 Windows。

## 修法

1. **PathSafety.subtreeContainmentFilter(cwd)**(stream walk 用):walk 是前序 DFS
   (父目录先于子条目产出),对每个**目录**做一次 `isInside` 真实路径锚定
   (junction 链在 toRealPath 解开),越界目录记入集合、其子孙按"父目录在集合中"
   传染跳过。文件不做 realpath(两次 syscall/文件在大仓库不可接受;目录数远小于
   文件数,锚定目录即覆盖"经链接目录逃逸"这一唯一向量),文件自身的符号链接仍由
   既有的 `isSymbolicLink` 过滤负责。POSIX 上无 junction,对合法目录多一次
   realpath、无行为变化。
2. **GrepTool / GlobTool**:walk 过滤链头部接入上述过滤器。
3. **RepoMapTool**(walkFileTree,可真剪枝):`preVisitDirectory` 里对目录做
   `isInside` 锚定,越界整树 `SKIP_SUBTREE`;`visitFile` 补 `attrs.isSymbolicLink()`
   跳过(round 490 同族,此前 RepoMap 一直没这层)。

## 验证

新增 WalkerJunctionTest:

- Windows(实测跑过):`mklink /J` 建junction → Grep 读不到机密内容(无匹配)、
  Glob 列不出 `link/leak.txt`、RepoMap 图里没有区外 Java 类;区内文件/类不受影响;
- POSIX(门控):符号链接**文件**对 RepoMap/Grep 不可见。

全量 1079 测试全绿(1077 + 新增 2,其中 1 例 POSIX 门控跳过)。

测试调试札记(留给后来人):① Java glob 的 `**/*` 只匹配至少一层子目录的文件,
根层文件不命中,断言"区内文件可见"要用 `**`;② Grep 的"无匹配"提示会回显
pattern 本身,pattern 与文件内容要刻意用不同的词,否则断言误判。

## 第 3~6 批 review 结论(同日完成,无必修项)

- **loop+llm**:AgentLoop 孤儿 tool_use 回填覆盖全部出口(预算熔断/取消/中断/停因
  异常),AutoCompactor 边界双约束合并修复(round 489/507)正确;双 Provider 流解析
  的 R491(截断检测)/R515(start 帧空占位符)修复到位。
- **mcp**:StdioTransport 环境净化 + 读超时失效位设计好;JsonRpcClient 同步模型干净;
  HttpTransport NEW/LEGACY 双模式 + 会话重置近期有专门迭代(ADR-012/013)。
- **cli+tui+session**:HeadlessHttpServer 回环绑定 + 强制 Bearer + 常量时间比较 +
  限量读;Session 原子重写 + O(1) 追加 + resume 孤儿修复;SessionJanitor 只认
  `.jsonl.tmp` 残留。WebFetch 已有逐跳 SSRF 校验(R502)。
- 未发现新的必修缺陷——这四批的历史审查密度可见一斑。

## 遗留(挂账,后续轮次)

- Edit/Write 的原子替换用**固定**临时文件名 `<target>.tmp`(P4):跨进程并发编辑同一
  文件时共用 tmp 路径可能互相覆盖/NoSuchFile,建议唯一化(pid/nanoTime);
- StdioTransport.close 用 `descendants()` 级联,与 BashTool R452 的 Windows
  `taskkill /T` 口径不一致(taskkill 树杀更可靠),建议对齐;
- OpenAI 兼容网关若在单帧发完整 tool_calls 且不带 `index`,多个调用会并进同一
  累加器(P4 边缘);
- 批次 1 的 P2(AgentLoop preflight 的 insideCwd 硬编码 true,边界靠约定而非机制)
  仍挂账,见 notes/428。
