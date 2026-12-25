#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""jclaude-batch-doc 第 1 步：为 j-claude-code 的一个批次组装事实包 input.json。

用法：
  python jclaude_batch_input.py --batch 71 [--notes notes.md]
         [--date 2026-12-25] [--max-diff 24000] [--out target/jclaude-batch-doc/.../input.json]

只读仓库，不改任何文件；缺什么就留空并在 stderr 提示，不编造。
仓库根默认是脚本所在仓库（scripts/jclaude-batch-doc/ 的上两级），可用
--repo 或环境变量 JCLAUDE_CODE_REPO 覆盖；git 解析顺序：环境变量 JCC_GIT、
PATH 中的 git、常见本机路径。
"""
from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import subprocess
import sys
from datetime import datetime
from pathlib import Path

DEFAULT_REPO = Path(__file__).resolve().parents[2]
GIT_CANDIDATES = [
    r"D:/software/Git/cmd/git.exe",
    "git",
]


def resolve_repo(value: str = "") -> Path:
    """解析仓库根：显式参数 > 环境变量 > 脚本所在仓库。"""
    if value:
        return Path(value).expanduser().resolve()
    env = os.environ.get("JCLAUDE_CODE_REPO", "").strip()
    if env:
        return Path(env).expanduser().resolve()
    return DEFAULT_REPO


def find_git() -> str:
    """优先环境变量，其次 PATH，最后兼容旧机硬编码路径。"""
    env = os.environ.get("JCC_GIT", "").strip()
    candidates = [env] if env else []
    which = shutil.which("git")
    if which:
        candidates.append(which)
    candidates.extend(GIT_CANDIDATES)
    for candidate in candidates:
        if not candidate:
            continue
        try:
            r = subprocess.run([candidate, "--version"], capture_output=True, text=True, timeout=10)
            if r.returncode == 0:
                return candidate
        except Exception:
            continue
    return "git"


def _run(cmd: list[str], cwd: Path) -> tuple[str, str]:
    r = subprocess.run(
        cmd,
        cwd=str(cwd),
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        timeout=120,
    )
    return (r.stdout or "").strip(), (r.stderr or "").strip()


def _git(repo: Path, git_bin: str, *args: str) -> str:
    return _run([git_bin, "-c", "safe.directory=*", "-C", str(repo), *args], repo)[0]


def batch_docs(repo: Path) -> list[tuple[int, Path]]:
    """返回 [(批次号, 改进记录路径)]，按批次号升序。"""
    out: list[tuple[int, Path]] = []
    docs = repo / "docs"
    if not docs.is_dir():
        return out
    for p in docs.glob("改进记录-*.md"):
        m = re.search(r"批次\s*(\d+)", p.name)
        if m:
            out.append((int(m.group(1)), p))
    return sorted(out)


def changelog_entry(repo: Path, batch: int) -> str:
    p = repo / "CHANGELOG.md"
    if not p.exists():
        return ""
    pat = re.compile(rf"第\s*{batch}\s*批")
    for line in p.read_text(encoding="utf-8", errors="replace").splitlines():
        if line.lstrip().startswith("-") and pat.search(line):
            return line.strip()
    return ""


def surefire_summary(repo: Path) -> dict:
    """把 target/surefire-reports/*.txt 汇总成测试数字；没有报告返回空 dict。"""
    d = repo / "target" / "surefire-reports"
    if not d.is_dir():
        return {}
    tests_run = failures = errors = skipped = classes = 0
    for p in d.glob("*.txt"):
        m = re.search(
            r"Tests run:\s*(\d+),\s*Failures:\s*(\d+),\s*Errors:\s*(\d+),\s*Skipped:\s*(\d+)",
            p.read_text(encoding="utf-8", errors="replace"),
        )
        if m:
            classes += 1
            tests_run += int(m.group(1))
            failures += int(m.group(2))
            errors += int(m.group(3))
            skipped += int(m.group(4))
    if not classes:
        return {}
    return {
        "test_classes": classes,
        "tests_run": tests_run,
        "failures": failures,
        "errors": errors,
        "skipped": skipped,
        "passed": tests_run - failures - errors - skipped,
    }


def java_stats(repo: Path) -> dict:
    """统计 src/main/java 与 src/test/java 的文件数和行数。"""
    out: dict[str, int] = {}
    for key, sub in (("main", "src/main/java"), ("test", "src/test/java")):
        root = repo / sub
        fs = list(root.rglob("*.java")) if root.is_dir() else []
        out[key + "_files"] = len(fs)
        out[key + "_lines"] = sum(
            len(p.read_text(encoding="utf-8", errors="replace").splitlines()) for p in fs
        )
    return out


def collect_input(
    repo: Path,
    batch: int,
    notes: str = "",
    date_override: str = "",
    max_diff: int = 24000,
    git_bin: str | None = None,
) -> tuple[dict, list[str]]:
    """收集事实包；返回 (input_data, warnings)。"""
    git_bin = git_bin or find_git()
    warnings: list[str] = []

    log = _git(
        repo,
        git_bin,
        "log",
        "--format=%H|%ad|%s",
        "--date=format:%Y-%m-%d %H:%M",
    )
    commit = commit_subject = commit_date = ""
    pat_en = re.compile(rf"\(batch\s*{batch}\)", re.I)
    pat_cn = re.compile(rf"(第\s*{batch}\s*批|批次\s*{batch})(?!\d)")
    candidates = []
    for line in log.splitlines():
        parts = line.split("|", 2)
        if len(parts) != 3:
            continue
        if pat_en.search(parts[2]) or pat_cn.search(parts[2]):
            candidates.append(parts)
    pick = next((c for c in candidates if pat_en.search(c[2])), candidates[0] if candidates else None)
    if pick:
        commit, commit_date, commit_subject = pick[0], pick[1], pick[2]
    else:
        warnings.append(f"没在 git log 里找到批次 {batch} 的 commit")

    date = date_override or (commit_date[:10] if commit_date else datetime.now().strftime("%Y-%m-%d"))
    commit_body = git_stat = diff_excerpt = base_sha = base_subject = ""
    if commit:
        commit_body = _git(repo, git_bin, "show", "-s", "--format=%b", commit)
        git_stat = _git(repo, git_bin, "show", "--stat", "--format=", commit)[:6000]
        diff_excerpt = _git(
            repo, git_bin, "show", "--format=", "--unified=1", commit, "--", "src/main", "src/test"
        )[:max_diff]
        base_sha = _git(repo, git_bin, "rev-parse", "--short", f"{commit}^")
        base_subject = _git(repo, git_bin, "log", "-1", "--format=%s", f"{commit}^")

    changelog = changelog_entry(repo, batch)
    if not changelog:
        warnings.append(f"CHANGELOG.md 里没找到第 {batch} 批的条目")

    prev_doc = ""
    prev_doc_text = ""
    prior = [(n, p) for n, p in batch_docs(repo) if n < batch]
    if prior:
        _, prev_path = prior[-1]
        prev_doc = str(prev_path.relative_to(repo)).replace("\\", "/")
        prev_doc_text = prev_path.read_text(encoding="utf-8", errors="replace")
    else:
        warnings.append("没找到上一批的改进记录（prev_doc_text 为空）")

    open_items_path = repo / "docs" / "OPEN-ITEMS.md"
    open_items = (
        open_items_path.read_text(encoding="utf-8", errors="replace")[:1500]
        if open_items_path.exists()
        else ""
    )
    if not open_items:
        warnings.append("docs/OPEN-ITEMS.md 不存在或为空")

    note_text = ""
    if notes:
        np = Path(notes)
        if not np.is_absolute():
            np = Path.cwd() / np
        if np.exists():
            note_text = np.read_text(encoding="utf-8", errors="replace")
        else:
            warnings.append(f"notes 文件不存在: {np}")

    data = {
        "project": "j-claude-code",
        "template": "jclaude-batch",
        "batch": batch,
        "date": date,
        "commit": commit,
        "commit_short": commit[:7] if commit else "",
        "commit_subject": commit_subject,
        "commit_body": commit_body,
        "base_sha": base_sha,
        "base_subject": base_subject,
        "git_stat": git_stat,
        "diff_excerpt": diff_excerpt,
        "changelog_entry": changelog,
        "prev_doc": prev_doc,
        "prev_doc_text": prev_doc_text,
        "open_items": open_items,
        "test_summary": surefire_summary(repo),
        "code_stats": java_stats(repo),
        "operator_notes": note_text,
    }
    return data, warnings


def default_run_dir(repo: Path, timestamp: str | None = None) -> Path:
    ts = timestamp or datetime.now().strftime("%Y%m%d-%H%M%S")
    return repo / "target" / "jclaude-batch-doc" / ts


def main(argv: list[str] | None = None) -> int:
    try:
        sys.stdout.reconfigure(encoding="utf-8")
        sys.stderr.reconfigure(encoding="utf-8")
    except Exception:
        pass
    ap = argparse.ArgumentParser(description="组装 jclaude-batch-doc 事实包 input.json（只读）")
    ap.add_argument("--batch", type=int, required=True, help="批次号，如 71")
    ap.add_argument("--notes", default="", help="口述要点 md（可省）")
    ap.add_argument("--date", default="", help="覆盖日期 YYYY-MM-DD（默认取 commit 日期）")
    ap.add_argument("--max-diff", type=int, default=24000, help="diff 摘录最大字符数")
    ap.add_argument("--out", default="", help="输出 input.json 路径")
    ap.add_argument("--repo", default="", help="仓库根（默认脚本所在仓库）")
    a = ap.parse_args(argv)
    repo = resolve_repo(a.repo)

    data, warnings = collect_input(repo, a.batch, a.notes, a.date, a.max_diff)
    out = Path(a.out) if a.out else default_run_dir(repo) / "input.json"
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")

    print(f"input.json -> {out}")
    print(f"  batch={a.batch} date={data['date']} commit={data['commit'][:8] or '-'} base={data['base_sha'] or '-'}")
    print(f"  subject={data['commit_subject'][:80]}")
    print(
        f"  git_stat={len(data['git_stat'])}字 diff_excerpt={len(data['diff_excerpt'])}字 "
        f"changelog={len(data['changelog_entry'])}字"
    )
    print(
        f"  prev_doc={data['prev_doc'] or '(缺)'} prev_text={len(data['prev_doc_text'])}字 "
        f"open_items={len(data['open_items'])}字 notes={len(data['operator_notes'])}字"
    )
    for w in warnings:
        print("  ⚠ " + w, file=sys.stderr)
    print(f"NOTES > {out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())