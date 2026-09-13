# 406 — Edit 的 read-before-write 加固:内容指纹 + 独占锁(R497)

> 修的是报告 §1 #14(`Edit` 的 read-before-write TOCTOU)与 §4 第 13 条
> (建议的修法原文:"`FileChannel.lock()` + 内容哈希")。
> 这条此前一直被记为"未修",也是该报告列的**最后一项**未修条目。

---

## 1. 洞在哪:两层窗口,两种漏法

原实现的校验只有一步:比 `(mtime, size)` 是否与 `Read` 时记下的一致。

**窗口 A(Read → Edit)**:两次之间被外部改写。`(mtime, size)` 有两类漏:
- **同长度改写**(`aXbY` → `aXcZ`):**size 不变**;
- **mtime 粒度粗**(某些文件系统/网络盘秒级):同一秒内两次写入 mtime 相同。

两者都能让 Edit 认为"文件还是我读过的那份"。

**窗口 B(Edit 内部,读 → 写之间)**:原实现"读内容 → 校验 → 写盘"全程无锁。

后果都一样:Edit 把外部改动**静默覆盖**(lost update)。注意这不是"报错太严"的问题,
而是**悄悄改坏别人的东西** —— `FileStateCache` 的类注释当初把这个代价写成
"检测不到(接受,与官方一致)",本轮把它收掉。

## 2. 修法:三层,各挡一类

| 层 | 挡什么 | 代价 |
|---|---|---|
| `(mtime, size)`(原有) | 绝大多数外部改动,最便宜 | 零 |
| **内容 SHA-256 指纹**(新增) | 同长度改写 / mtime 粒度粗 | 每次 Read 多一次全量读(≤ 8 MiB) |
| **独占文件锁**(新增) | 同为 jcc 的并发写入者(进程内与跨进程) | 拿不到锁时要重试一次 |

### 指纹的落点

`FileStateCache.FileState` 加一个 `contentHash`:

- `ReadTool` / `WriteTool` 记账时带上指纹(Read 读全文件算一次;Write 用**刚写下去的那串字节**算);
- `EditTool` 持锁重读文件后算一次,与记录值比对;
- 三条路径是**同一算法、同一字节基础**,所以可比 —— 这一条由
  `fileFingerprintAndByteFingerprintAgree` 守住(两者一旦不一致,校验会变成"永远不通过"
  或更糟"永远通过")。

### 写后必须刷新指纹

`Edit` 成功后要用**写后的新指纹**刷新缓存。漏了这一步,同一文件的第二次 Edit 必然
撞上"内容指纹不一致"而自杀 —— 与当年"写后 mtime 没刷新"是同一类错误,
故单独立了一条用例钉住。

### 锁:用 `tryLock` 而不是 `lock`

`lock()` 会阻塞到对方写完;极端情况是另一个进程卡死,把本会话一起拖住。
`tryLock()` 拿不到就报"文件正被写入,请稍后重试",代价是并发编辑同一文件时后到者要重试一次。

**如实说明边界**:`FileChannel.lock()` 只对**参与加锁的写入者**互斥。
不参与加锁的外部进程(比如编辑器、构建工具)仍可能落在"重读 → 写盘"之间。
这一层是"收窄窗口",不是"消灭竞态",文档与代码注释都按这个口径写,不假装是完整方案。

### 退化行为(必须理解,不能当一致)

文件超过 8 MiB 或读取失败时,指纹为 `null` = **本次无法校验**,退回 `(mtime, size)` 口径。
**`null` 绝不能当作"内容一致"。** 取这个上限的理由:为超大文件在每次 Read 时多做一次
全量读不值当,而那类文件本来也不是 Edit 的主要对象。

这条退化被**显式写成用例**(`withoutFingerprintOnlyMtimeSizeProtects`):
将来谁想把"null 即拒绝"或"默认当一致"改掉,都必须正面处理它,而不是悄悄漂移。

## 3. 招牌用例:证明抓到它的是指纹,不是 mtime

```java
Files.writeString(file, "aXbY");              // 读之前
cache.markRead(file, 当前 mtime, 4, 指纹);
Files.writeString(file, "aXcZ");              // 外部改写:同样 4 字节
Files.setLastModifiedTime(file, 原 mtime);    // 并把 mtime 复位 → (mtime,size) 完全一致
// Edit(old="X", new="Z") → 必须以"内容指纹不一致"拒绝,且文件保持 "aXcZ"
```

用例刻意选用"**外部改写保留了 `old_string`**"的形状:这样若指纹层失效,Edit 会**顺利跑完**
并覆盖他人的改动。实测变异结果正是这句:
`Expected ToolException to be thrown, but nothing was thrown` —— lost update 复现。
(如果外部改写把 `old_string` 改没了,没有指纹层时会以"old_string 不存在"这种
误导性理由失败,证明力反而弱。)

## 4. 验证

- 新增 `EditToolFingerprintTest` **6 例**;既有 `EditToolTest` 11 例、`WriteToolTest` 4 例、
  `ReadToolTest` 7 例**零改动全绿**(三参 `markRead` 重载保留 = 无指纹的老口径不破坏)
- **变异验证 2 处全中**:去掉指纹校验 → 招牌用例红(Edit 静默覆盖);写后不刷新指纹 → 红
- 非 UTF-8 文件仍给出同一句可读错误(把 `Files.readString` 换成自写严格解码后,
  这条契约单独有用例守)
