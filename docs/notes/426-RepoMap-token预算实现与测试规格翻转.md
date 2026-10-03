# 426 · RepoMap 的 token 预算:把"已声明未实现"兑现成契约

> 2026-10-04 · 一处 SRS 承诺的兑现,以及一个"测试钉现状"如何被正确翻转的样本。

## 起因:三个来源指向同一处未兑现的契约

1. **工程记录:114** 写着 "FR-15 RepoMap 工具(PageRank + token 预算)",:129 的能力表同样列了
   "正则提取 Java 类/方法签名 + 行号 + **token 预算**" —— token 预算是 SRS 层面的要求。
2. `RepoMapTool.spec()` 向模型声明了 `max_tokens`(integer,"输出 token 预算(默认 1024);超出则截断")。
3. `RepoMapTool.invoke()` **从头到尾没有读取该字段**;类注释自己在"已知偏差"里承认了这点。

也就是说:这不是"少个功能",而是**一份对模型公开的契约 + 一条 SRS 要求,同时没有实现**。
模型按 schema 传 `max_tokens=200`,会得到一份完全不受约束的输出 —— 它无从判断自己被截断了。

## 为什么必须改测试,而不是让测试继续"钉现状"

`RepoMapToolTest.maxTokensParamIsDeclaredButNotEnforced` 原本断言"传 `max_tokens` 不影响输出",
注释写着"测试钉现状而非理想规格,防'测试改规格'"(notes/215 D1)。这条纪律本身是对的,
但它有个前提:**现状是可信的**。

这里现状不可信 —— 它与 SRS 和 schema 都冲突。于是"钉现状"实际上把一个待兑现的承诺
焊死成了"既定行为"。正确顺序是:

> 规格变更在前(SRS 已经要求)→ 实现跟上 → 测试翻转为正向断言并写明为什么翻转。

新用例 `maxTokensBudgetTruncatesAtFileBoundary` / `firstFileBlockIsAlwaysKeptEvenWhenBudgetIsTiny`
等 6 例锁的是新规格,类 Javadoc 里保留了翻转的理由,免得后人看到"测试和注释里的历史偏差相反"又给改回去。

## 三个关键取舍

### 1. 截断粒度 = 整文件,而不是整行

半张文件的方法列表比没有更危险:模型会以为那就是该文件的全部,进而漏掉后面真正要找的符号。
所以预算判定放在**文件块**这一层:整块能放下就放,放不下就停,并在末尾标注。

### 2. 第一个文件块无条件保留

`max_tokens=1` 时若如实执行,输出是空字符串 —— 模型既看不到仓库长什么样,也看不出"被截断了",
这比超预算更糟。本工具的核心用途是"知道去哪找",所以**首个文件块无条件保留**,哪怕它自己就超预算。
这与 `BashTool` 的"footer 恒保留"是同一种取舍:关键信息优先于预算。

### 3. `<= 0` 走默认(1024),而不是"输出为空"

与 `BashTool.envLong` 的口径一致:模型入参是不可信输入,不能让它把工具变成不可用状态。
非法值(非整数 / 0 / 负数)一律回退默认,而不是照做。

## 为什么给 `TokenEstimator` 开 `estimateText`,而不是在工具里自己算

折算规则(ASCII 4.0 字符/token、CJK 1.2、其余 2.0,notes/34 D1)已经存在于
`TokenEstimator.tokensOf`,但它是 private;对外只有吃 `List<Message>` 的 `estimate`。
在 `RepoMapTool` 里另写一份按字符折算,就是**第二份规则** —— 两处一旦漂移,
同一个"预算"在不同工具里含义不同,模型看到的截断行为也无从预期。

故新增 `TokenEstimator.estimateText(String)` 作为唯一出口,工具侧只调它。配套 4 例
(含 ASCII 4 字符/token 与 CJK 1.2 字符/token 的精度锁定)。

## 顺带修掉的一处文档不实

README「14 个内置工具」表里 `RepoMap` 的关键参数列写的是 **"(无参数)"** —— 与代码不符
(`path` 与 `max_tokens` 都在 schema 里)。这类不实描述比不写更坏:读者会据此以为无法调优。

## 验证

- `RepoMapToolTest` 10 例(原 4 + 新 6)、`TokenEstimatorTest` 13 例(原 9 + 新 4);
- 全量 **1073 / 0 失败 / 0 错误 / 2 跳过**,`./mvnw -B verify` BUILD SUCCESS(4m29s,含 jacoco 门禁与打包);
- BUNDLE 指令覆盖率 **77.48%**(改动前 77.4%,门禁 ≥75%)—— 新增代码全部有用例覆盖,未拉低门禁余量。

## 遗留

- `Cli.java:1555` 的 plan 模式仍"全屏审批 UI 未实现,notes/25 D5 范围" —— 属**主动裁剪的范围决定**,
  不是未兑现的契约,保持原样。
- 排序仍是"最后修改时间"而非 aider 的 PageRank:后者需要全仓词频统计,当前不引入(已在类注释"已知偏差"里写明)。
