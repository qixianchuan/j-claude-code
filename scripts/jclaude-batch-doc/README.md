# jclaude-batch-doc（仓库内本地流水线）

把一批 `j-claude-code` 改动整理成 `docs/改进记录-YYYY-MM-DD-批次N-主题.md` 初稿的本地工具链。脚本都在本目录，不依赖 Coze Studio；默认产物写到被 `.gitignore` 忽略的 `target/jclaude-batch-doc/`，不会污染工作区。

## 一条命令

在仓库根目录执行（PowerShell）：

```powershell
$py = "python"   # 也可以用本机 Python 3.12 的绝对路径
& $py scripts\jclaude-batch-doc\run_jclaude_batch_doc.py --batch 71 [--notes notes.md]
```

三步依次执行：

1. `jclaude_batch_input.py`：只读采集事实包 `input.json`；
2. `jclaude_batch_draft.py`：调用火山方舟 Agent Plan（默认 `ark-code-latest`）写 `draft.md`；
3. `check_jclaude_batch_doc.py`：18 项可判定校验，写 `check.txt`。

已有初稿、只想回放校验时加：

```powershell
& $py scripts\jclaude-batch-doc\run_jclaude_batch_doc.py --batch 69 `
  --draft-file docs\改进记录-2026-12-23-批次69-派生视图文件名可写性.md
```

默认运行目录是 `target\jclaude-batch-doc\<时间戳>-batchN\`，也可以用 `--run-dir` 指定。人确认 `draft.md` 后再落盘：

```powershell
& $py scripts\jclaude-batch-doc\jclaude_batch_accept.py --run target\jclaude-batch-doc\<run>
# 先看路径：加 --dry-run；同名覆盖：加 --force；自定义文件名：加 --name
```

`accept` 先校验初稿，再复核输出目录内的临时副本。两次均须退出码为 0 且末行为 `RESULT: PASS (18/18)`。`--name` 只接受单个文件名，目录用 `--out-dir` 指定。`--force` 在复核成功后替换旧稿；默认通过硬链接发布，目标已存在或文件系统不支持硬链接时失败，不覆盖已有文件。

## 仓库与 git 路径

- 仓库根默认取脚本所在仓库（本目录的上两级）；可用 `--repo <path>` 或环境变量 `JCLAUDE_CODE_REPO` 覆盖。
- git 查找顺序：`JCC_GIT` 环境变量、PATH、`D:/software/Git/cmd/git.exe`。换机器时优先设置 `JCC_GIT` 或保证 `git` 在 PATH。

## 模型配置

- API key 优先级：`--api-key` > 环境变量 `ARK_API_KEY` > `<repo>/.secrets/ark_api_key.txt`。
- `.secrets/` 已加入 `.gitignore`；不要把 key 写进脚本、文档或提交。优先用环境变量或密钥文件，避免把密钥放进命令行。
- 密钥文件位置可用 `JCLAUDE_BATCH_ARK_KEY_FILE` 覆盖；接口地址可用 `--base-url` 覆盖。命令日志中的 `--api-key` 值显示为 `<redacted>`，不修改实际子进程参数。
- 初稿被 `max_tokens` 截断（`finish_reason=length` 或 completion 触顶）时会自动翻倍重试，默认共尝试 2 次（含首次）。鉴权、网络或解析错误直接失败，不进入 token 翻倍重试。

## 事实包与 `--notes`

`jclaude_batch_input.py` 采集：`batch`、`date`、`commit`（按 commit subject 里的 `(batch N)` 或「第N批 / 批次N」找）、`base_sha`、`commit_subject`、`commit_body`、`git_stat`、`diff_excerpt`（仅 `src/main`、`src/test`）、`changelog_entry`、`prev_doc` / `prev_doc_text`、`open_items`、`test_summary`（`target/surefire-reports/*.txt` 汇总）、`code_stats`、`operator_notes`。

**事实包之外的数字**（例如定向回归的类级例数、人工旧稿里的历史数字）请写进 `--notes` 指向的 md；否则 J5 数字白名单会报未找到。后续批次的提交说明请带 `(batch N)`，历史第 70 批提交标题没有带批次号，直接回放第 70 批事实包会找不到提交，需要人工补 notes 或指定日期。

## 18 项校验

`check_jclaude_batch_doc.py` 校验标题（批次号/主题 4–60 字）、日期/基线/主题三件套、H2 骨架（背景/改动/验证/兼容性或剩余）、列表 ≥8、反引号标识 ≥5、数字白名单、路径白名单、禁词、TODO 占位符、篇幅 800–8000 字、验证节含数字。

`coze_check_jclaude.py` 是 Coze 画布 Code 节点使用的同源 Python 移植；测试里做 18 项同结果对拍。

## 测试

```powershell
cd scripts\jclaude-batch-doc
& $py -m unittest discover -s tests -v
```

覆盖 18 项逐规则失败、Coze/本地校验同源、事实包读取与 git mocks、草稿 HTTP 成功/截断重试、accept dry-run/落盘/拒绝失败稿，以及临时 git 仓库上的一键端到端与落盘。当前 30 个测试，含密钥日志脱敏、鉴权错误不重试、两种截断信号、校验退出码与发布保护。

## 与外部 Coze 流水线的关系

本目录只迁移了 `jclaude-batch-doc` 的本地流水线与校验同源副本；Coze 画布工厂/运行桥以及其他 Coze 流水线（`fapai-round-doc`、`multi-repo-cr`、`game-copy` 等）没有迁入本仓，原实现仍在外部 `workflow` / `coze-poc` 目录。Coze 画布 `jclaude-batch-doc-coze` 仍需本机 Coze Studio 与登录态，使用说明见 [docs/改进记录-流水线使用说明.md](../../docs/改进记录-流水线使用说明.md)。