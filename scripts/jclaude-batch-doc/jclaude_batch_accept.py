#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""jclaude-batch-doc · 人确认 → 落盘 helper。

人看过 <run>/draft.md 后运行：
  python jclaude_batch_accept.py --run target/jclaude-batch-doc/<ts> [--dry-run] [--force]
                                 [--name ...] [--out-dir ...] [--repo ...]

流程：找 draft.md / input.json → 跑 check 必须 PASS → 从标题推文件名
改进记录-<date>-批次<N>-<主题>.md → 复制到 docs/ → 落盘后再 check 一次。
"""
from __future__ import annotations

import argparse
import json
import re
import shutil
import subprocess
import sys
from pathlib import Path

DEFAULT_REPO = Path(__file__).resolve().parents[2]
HERE = Path(__file__).resolve().parent
CHECK = HERE / "check_jclaude_batch_doc.py"


def resolve_repo(value: str = "") -> Path:
    if value:
        return Path(value).expanduser().resolve()
    import os

    env = os.environ.get("JCLAUDE_CODE_REPO", "").strip()
    if env:
        return Path(env).expanduser().resolve()
    return DEFAULT_REPO


def derive_document_name(draft: str, inp: dict, custom_name: str = "") -> str:
    """从初稿标题推导落盘文件名（不含 .md）。"""
    batch = inp.get("batch")
    date = str(inp.get("date", ""))
    h1 = next((line.strip() for line in draft.splitlines() if line.strip().startswith("# ")), "")
    m = re.match(r"^#\s*第\s*\d+\s*批改进记录\s*[：:]\s*(.+)$", h1)
    if not m:
        raise ValueError(f"标题不是「# 第 N 批改进记录：…」：{h1!r}")
    full_theme = m.group(1).strip()
    theme = re.split(r"[（(]", full_theme)[0].strip() or full_theme
    theme = re.sub(r'[\\/:*?"<>|\s]+', "", theme)[:40]
    name = custom_name or f"改进记录-{date}-批次{batch}-{theme}"
    if name.endswith(".md"):
        name = name[:-3]
    return name


def find_draft(run_dir: Path) -> Path:
    for nm in ("draft.md", "rewrite.md"):
        p = run_dir / nm
        if p.exists():
            return p
    raise SystemExit(f"run 目录里没有 draft.md / rewrite.md：{run_dir}")


def find_input(run_dir: Path, explicit: str = "") -> Path:
    if explicit:
        p = Path(explicit)
        return p if p.is_absolute() else (Path.cwd() / p)
    cr = run_dir / "coze-result.json"
    if cr.exists():
        try:
            ij = json.loads(cr.read_text(encoding="utf-8", errors="replace")).get("input_json", "")
            if ij and Path(ij).exists():
                return Path(ij)
        except Exception:
            pass
    p = run_dir / "input.json"
    if p.exists():
        return p
    raise SystemExit("找不到 input.json：用 --input 指定（或 coze-result.json 里带 input_json）")


def run_check(check: Path, draft: Path, inp: Path, report: Path | None = None,
              repo: Path | None = None) -> tuple[int, str]:
    cmd = [sys.executable, str(check), "--draft", str(draft), "--input", str(inp)]
    if report is not None:
        cmd += ["--report", str(report)]
    if repo is not None:
        cmd += ["--repo", str(repo)]
    cp = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace")
    return cp.returncode, cp.stdout or ""


def main(argv: list[str] | None = None) -> int:
    try:
        sys.stdout.reconfigure(encoding="utf-8")
    except Exception:
        pass
    ap = argparse.ArgumentParser(description="jclaude-batch-doc 人确认后落盘")
    ap.add_argument("--run", required=True, help="run 目录（相对 cwd 或绝对）")
    ap.add_argument("--input", default="", help="input.json 路径（默认从 run 目录或 coze-result.json 找）")
    ap.add_argument("--name", default="", help="落盘文件名（不含 .md）")
    ap.add_argument("--out-dir", default="", help="落盘目录（默认 <repo>/docs）")
    ap.add_argument("--force", action="store_true", help="覆盖已存在的同名文件")
    ap.add_argument("--dry-run", action="store_true", help="只校验并打印将落盘的路径，不复制")
    ap.add_argument("--repo", default="", help="仓库根（默认脚本所在仓库）")
    a = ap.parse_args(argv)

    repo = resolve_repo(a.repo)
    run_dir = Path(a.run)
    if not run_dir.is_absolute():
        run_dir = Path.cwd() / run_dir
    draft_p = find_draft(run_dir)
    inp_p = find_input(run_dir, a.input)

    cp_rc, out = run_check(CHECK, draft_p, inp_p, run_dir / "check.txt", repo)
    res = [line for line in out.splitlines() if line.startswith("RESULT")]
    if cp_rc != 0 or not res or "PASS" not in res[-1]:
        print(out[-2000:])
        raise SystemExit(f"check 不是 PASS，不能落盘（输出见上；完整报告 → {run_dir / 'check.txt'}）")
    print(res[-1])

    inp = json.loads(inp_p.read_text(encoding="utf-8"))
    draft = draft_p.read_text(encoding="utf-8", errors="replace")
    try:
        name = derive_document_name(draft, inp, a.name)
    except ValueError as e:
        raise SystemExit(str(e))

    out_dir = Path(a.out_dir) if a.out_dir else repo / "docs"
    dest = out_dir / f"{name}.md"
    if dest.exists() and not a.force:
        raise SystemExit(f"已存在：{dest}（要覆盖加 --force，或换 --name）")

    print(f"name  : {dest.name}")
    print(f"  from: {draft_p}")
    print(f"  input: {inp_p}  (batch={inp.get('batch')} date={inp.get('date')})")
    if a.dry_run:
        print("dry-run: 未复制")
        return 0
    out_dir.mkdir(parents=True, exist_ok=True)
    existed = dest.exists()
    shutil.copyfile(draft_p, dest)
    cp2_rc, out2 = run_check(CHECK, dest, inp_p, None, repo)
    res2 = [line for line in out2.splitlines() if line.startswith("RESULT")]
    print(f"accepted -> {dest}")
    print(f"  recheck: {res2[-1] if res2 else 'NO RESULT'}")
    if cp2_rc != 0:
        if not existed:
            dest.unlink(missing_ok=True)
            print(f"  rolled back: removed {dest}", file=sys.stderr)
        raise SystemExit("落盘后复核没 PASS —— 请检查文件")
    return 0


if __name__ == "__main__":
    sys.exit(main())