# 29 · Bash 超时官方口径学习(方向 A2)

> 学习记录(2026-09-06)
> 目的:Bash 命令超时是否可配/如何对齐官方。
> 输入:官方 tools 参考(Bash tool behavior Timeout and output limits)+ env-vars + platform Bash tool 文档 + 本机 BashTool 审计。

---

## 1. 官方口径(核心)

| 项 | 官方值 | 说明 |
|---|---|---|
| timeout 参数 | 毫秒,**默认 120000(2 min),最大 600000(10 min)** | 模型按需给超长命令传 timeout |
| BASH_DEFAULT_TIMEOUT_MS | 120000 | 环境变量覆盖默认 |
| BASH_MAX_TIMEOUT_MS | 600000 | 环境变量覆盖**上限**;有效上限 = max(MAX, DEFAULT) |
| 超时行为 | 杀掉 shell **及它启动的所有进程**(进程组),重启会话 | 不清理会泄漏子进程 |

**关键洞察**:官方不是"用户配死超时",而是 **模型每调用可选传 timeout + 系统设 DEFAULT/MAX 双界**。
模型知道命令可能要 5 分钟(编译/长测试)→ 显式传 300000;系统 cap 到 MAX 防失控。

## 2. 本机审计(BashTool.java)

| 现状 | 与官方差距 |
|---|---|
| schema 已有 `timeout`(整数,描述"默认 120000") | ✅ 参数形态一致 |
| `timeoutMs <= 0 → DEFAULT_TIMEOUT_MS(120s)` | 缺 **MAX 上限截断**(模型传 3600000 会真的跑 1 小时) |
| 硬编码常量,无 env 覆盖 | 缺 `JCC_BASH_DEFAULT_TIMEOUT_MS`/`JCC_BASH_MAX_TIMEOUT_MS` 环境变量 |
| 超时后 `process.destroy()`(看代码细节待确认进程组) | 需确认是否杀进程组/子进程(Java 无 posix 进程组 API,实践 = destroy + destroyForcibly 兜底) |
| 类注释"默认超时 120s,输出上限 30k" | 基本对齐官方 |

**方向修正**(用户原预设"硬编码不可配"不准确):参数已可配,本轮真正提升 =
① **MAX 上限截断**(防模型传超大值挂死);② **env 双界覆盖**(DEFAULT/MAX,对齐官方命名);
③ 超时清理加固(destroyForcibly 兜底 + 注释进程组局限)。

## 3. 设计决策

| # | 决策 | 内容 |
|---|---|---|
| D1 | 上限截断 | `effective = min(requested > 0 ? requested : DEFAULT, MAX)`;MAX 默认 600000(官方 10min) |
| D2 | env 双界 | `JCC_BASH_DEFAULT_TIMEOUT_MS`(默认 120000)/ `JCC_BASH_MAX_TIMEOUT_MS`(默认 600000),启动读一次;对齐官方 BASH_* 命名 |
| D3 | 清理加固 | 超时:先 destroy() → 短暂等 → destroyForcibly() 兜底(Java 无进程组,kill 树靠 OS 行为,注释局限) |
| D4 | schema 描述更新 | timeout 描述注明"默认 120000,上限 600000,超长命令请显式传大值" |
| D5 | 输出错误文案 | 超时提示含实际生效上限,便于模型下次调参 |

## 4. 落地映射

| 学到 | 落地 |
|---|---|
| timeout 参数 + DEFAULT/MAX 双界 | BashTool:MAX 截断 + env 双界 + schema 描述 |
| 超时杀进程树 | destroy/destroyForcibly 兜底路径 |
| SRS FR-11(Bash) | 补"timeout 参数、默认/上限、env 覆盖"规格行 |

## 5. 验证

- 单测:传超 MAX → 生效上限 = MAX;传负/0 → DEFAULT;env 覆盖 DEFAULT/MAX 生效;
- 超时行为(真跑长命令)依赖 OS 计时,单测只验参数解析/截断逻辑(ShellRunner 参数层)。
