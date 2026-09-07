# 34 · CJK token 估算与压缩触发(round 32 计划)

> 学习记录(2026-09-07)
> 目的:审计发现 `TokenEstimator` 按 UTF-16 字符/4.0 折算,中文**低估 3~6 倍** → 中文项目压缩永不触发 → 上下文溢出 400。
> 输入:TokenEstimator.java 源码审计 + Claude tokenizer 官方/第三方口径 + opencode(ACP)估算策略。

---

## 1. 现状审计(TokenEstimator.java)

| 缺陷 | 位置 | 后果 |
|---|---|---|
| `CHARS_PER_TOKEN = 4.0`(英文经验法则) | L28 | CJK 1 字 ≈ 1~2 token,只算 0.25~0.5,低估 3~6 倍 |
| `usageRatio` 用 `Math.min(1.0, ...)` 夹断 | L74 | 超限时仍返回 1.0,`status` 的 `ratio > 1.0` 分支永不成立 → **OVER_LIMIT 不可达** |
| 按 JSON 字符串长度折算 | L45 | 中文 JSON 转义后字符数膨胀,进一步失真 |

类注释已如实写明缺陷与后果,但实现未修。

## 2. Claude tokenizer 对 CJK/代码的实际行为(学习)

| 来源 | 口径 |
|---|---|
| Anthropic 官方 token-counting 文档 | 提供 `count_tokens` API endpoint 精确计数;token 数是估算值,与模型版本有关(Opus 4.7+ 新 tokenizer 同文本多 ~30%) |
| Sander Land(Claude 3 tokenizer 逆向) | CJK/韩文/emoji **无词界,逐字符 token 化**;常见字 ≈ 1 token/字(输入侧),输出侧偶发 +1(前导空格);未分配 Unicode 字符按 UTF-8 字节回退 |
| ClaudeGuide 经验表 | 英文 ~4 chars/token;代码 ~3.5;JSON ~3.5;CJK ~1.5 chars/token(即 1 字 ≈ 0.7 token,取保守 1.2~1.5 chars/token) |

**结论**:CJK 1 字符 ≈ 1 个 token(或略少),ASCII ~4 字符 ≈ 1 token。按码点分类估算可把误差从 3~6 倍压到 ±30% 内。

## 3. opencode(ACP)策略(学习)

- **API 数据优先**:优先用最近 assistant 消息里 provider 回报的 `tokens`(input+cache_read+cache_write+output+reasoning);本地估算仅作 fallback。
- **本地估算**:用 `@anthropic-ai/tokenizer`(模型侧同款),保证 CJK/代码计数一致——**精确 tokenizer 而非经验法则**。
- **system prompt 独立估算**:从首个 assistant 消息的 input tokens 减去首条 user 消息估算值,隔离 system+tools(5~15K tokens)。

本项目取舍(NFR-7 依赖最小,不引 tokenizer 库):**码点分类估算** + 保留 API 计数升级路径(与 A4 并行思路一致)。

## 4. 设计决策(收敛)

| # | 决策 | 内容 |
|---|---|---|
| D1 | 按码点分类估算 | 遍历 JSON 字符串的 codePoint:ASCII 0x00~0x7F 按 4 字符/token;CJK(0x4E00~0x9FFF 等表意区)按 1.2 字符/token(≈0.83 token/字,保守不低估);其余(emoji/符号)按 2 字符/token |
| D2 | 修 usageRatio 夹断 | 去掉 `Math.min(1.0, ...)`,超限返回真实比例(>1.0);`status` 先判 `> 1.0`(OVER_LIMIT)再判 0.8/0.6;statusText 的百分比保持视觉不超 100(显示 min(100)) |
| D3 | 触发阈值不变 | AutoCompactor 仍用 `contextLimit - buffer` 作触发线;估算更准后中文会话能按时触发,不误伤英文 |
| D4 | 不引 tokenizer 库 | NFR-7;码点分类足够把误差压到可接受区间,精确计数留 `count_tokens` API 升级路径 |
| D5 | 测试 | 中英对照:1000 字中文估算应在 800~1200 token(1.2 chars/token → 833);1000 英文字符 ≈ 250 token;构造中文长会话断言压缩在超窗时触发、OVER_LIMIT 可达 |

## 5. 落地映射

| 学到 | 落地 |
|---|---|
| CJK 逐字符 ~1 token | TokenEstimator 码点分类(CP 分类计数) |
| OVER_LIMIT 不可达 | usageRatio 去夹断 + status 判定顺序修正 |
| opencode API 优先 | 保留(本项目无 API 计数,记录升级路径) |
| 压缩触发 | 验证中文长会话能触发 AutoCompactor |
