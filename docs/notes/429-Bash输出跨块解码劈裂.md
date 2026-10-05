# 429 · BashTool 输出捕获:8KB 块边界劈开多字节字符

> 2026-10-05 · 分期分批 code review 第 1 批发现的 P3,已修(R520)。

## 现象

`StreamCapture` 此前按 8KB 字节块读子进程输出,每个块**独立** `new String(bytes, charset)`
解码。多字节字符集(GBK / UTF-8)的字符恰好横跨 8192 边界时被劈成两半,各自解码成替换符
U+FFFD —— 输出越长,跨边界次数越多,乱码点按固定比例出现。

中文 Windows 的 `native.encoding` 恰是 GBK:ShellRunner 特意选它来避免控制台输出乱码
(见其 `outputCharset()`),这个按块独立解码等于给那份精心选择的字符集埋了周期性乱码点。
30k 截断点同理:`room` 按字节算,截断可能落在字符中间。

## 根因

解码单元 = 读取块,而不是字符。字节 → 字符的转换是有状态的(半字符要跨块缓存),
`new String(bytes, offset, len, charset)` 是无状态一次性转换,天然处理不了跨界。

## 修法

改用 `InputStreamReader` 增量解码:Reader 内部缓存跨块的半字符;坏字节按 JCC 整体口径
替换为 U+FFFD 而不是抛异常(InputStreamReader 的默认 malformed 行为即 REPLACE)。
读取缓冲从 byte[8192] 换成 char[4096],截断丢弃发生在**解码后的字符**上,截断点
不再劈开字符。类与 `capturedText()` / `truncated()` 收窄为包私有(测试接缝,
同 `setAuditFileForTest` 先例)。

## 验证

新增 BashToolStreamCaptureTest 三例,全部针对"旧实现必挂"的构造:

1. **跨块完整**:8191 个 ASCII + GBK 的 `中`(0xD6D0)—— 旧实现第一块以孤立 0xD6 结尾,
   必出 U+FFFD;新实现 `a中尾部` 完整、无替换符;
2. **上限截断**:上限 +10 字符 → 长度恰停上限、置截断标记;
3. **截断点在字符边界**:上限-1 个 ASCII + 双字节字符 + 尾巴 → 截断后以完整的 `中`
   结尾,长度恰等于上限。

全量 1077 测试全绿。
