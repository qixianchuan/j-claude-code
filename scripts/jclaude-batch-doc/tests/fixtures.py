# -*- coding: utf-8 -*-
"""jclaude-batch-doc 测试共用夹具。"""
BATCH = 71
DATE = "2026-12-25"
BASE_SHA = "1234abc"

PATHS = [
    "scripts/jclaude-batch-doc/jclaude_batch_input.py",
    "scripts/jclaude-batch-doc/jclaude_batch_draft.py",
    "scripts/jclaude-batch-doc/check_jclaude_batch_doc.py",
    "scripts/jclaude-batch-doc/jclaude_batch_accept.py",
    "scripts/jclaude-batch-doc/README.md",
    "docs/README.md",
    "docs/OPEN-ITEMS.md",
    "CHANGELOG.md",
    "src/main/java/A.java",
    "input.json",
    "draft.md",
    "draft.meta.json",
]


def make_input(batch: int = BATCH, date: str = DATE, base_sha: str = BASE_SHA) -> dict:
    return {
        "project": "j-claude-code",
        "template": "jclaude-batch",
        "batch": batch,
        "date": date,
        "commit": "abcdef1234567890",
        "commit_short": "abcdef1",
        "commit_subject": f"feat(workflow): migrate pipeline (batch {batch})",
        "commit_body": "",
        "base_sha": base_sha,
        "base_subject": f"test: previous batch",
        "git_stat": "\n".join(PATHS),
        "diff_excerpt": "\n".join(PATHS),
        "changelog_entry": f"- 流水线迁入（第 {batch} 批）：测试 2 例。",
        "prev_doc": "docs/改进记录-2026-12-23-批次70-PIT分片基线刷新.md",
        "prev_doc_text": "上一批样张：第 70 批。",
        "open_items": "docs/OPEN-ITEMS.md 摘要。",
        "test_summary": {"test_classes": 1, "tests_run": 2, "failures": 0, "errors": 0, "skipped": 0, "passed": 2},
        "code_stats": {"main_files": 1, "main_lines": 1, "test_files": 1, "test_lines": 1},
        "operator_notes": "流水线迁入仓库，3 项改动，补测试与文档。",
    }


def valid_draft() -> str:
    return f"""# 第 {BATCH} 批改进记录：流水线迁入仓库

- **日期**：{DATE}
- **基线**：`{BASE_SHA}`（第 70 批，样例）
- **主题**：验证仓库内流水线脚本

## 背景

这一批把改进记录流水线迁入仓库，方便本地执行与跨机器复用。

## 改动

1. **事实包输入**
   - 新增 `scripts/jclaude-batch-doc/jclaude_batch_input.py`，读取 `docs/README.md` 与 `src/main/java/A.java`。
   - 输出 `input.json`，路径记录在 `docs/README.md` 中。
   - 保留 `CHANGELOG.md` 条目与 `docs/OPEN-ITEMS.md` 摘要。
   - 提供 `--batch` 参数与 `--notes` 参数。
2. **初稿生成**
   - 新增 `scripts/jclaude-batch-doc/jclaude_batch_draft.py`，通过模型接口生成 `draft.md`。
   - 支持 `ARK_API_KEY` 环境变量。
   - 记录 `draft.meta.json`。
3. **校验与落盘**
   - 新增 `scripts/jclaude-batch-doc/check_jclaude_batch_doc.py`，执行多项可判定校验。
   - 新增 `scripts/jclaude-batch-doc/jclaude_batch_accept.py`，确认后写入 `docs/`。

## 验证

- 事实包包含 `input.json` 与 `docs/README.md` 路径。
- 校验 2 例通过，输出 `RESULT: PASS`。
- 文档与脚本均位于 `scripts/jclaude-batch-doc/`。
- 列表项与反引号字段均覆盖。

## 剩余

- 后续可补充更多边界测试。
"""