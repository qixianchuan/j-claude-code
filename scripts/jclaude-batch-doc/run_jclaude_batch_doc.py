#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""jclaude-batch-doc 一键入口（本地）：事实包 → 初稿 → 18 项校验。

用法：
  python run_jclaude_batch_doc.py --batch 71 [--notes notes.md]
         [--run-dir target/jclaude-batch-doc/custom] [--api-key ark-...]
         [--draft-file existing.md]   # 不调 LLM，直接用已有初稿跑校验

默认输出到 <repo>/target/jclaude-batch-doc/<时间戳>-batchN/：
  input.json / draft.md / check.txt
人确认后再用 jclaude_batch_accept.py --run <run_dir> 落盘到 docs/。
"""
from __future__ import annotations

import argparse
import shutil
import subprocess
import sys
from datetime import datetime
from pathlib import Path

HERE = Path(__file__).resolve().parent
DEFAULT_REPO = HERE.parents[1]
INPUT_SCRIPT = HERE / "jclaude_batch_input.py"
DRAFT_SCRIPT = HERE / "jclaude_batch_draft.py"
CHECK_SCRIPT = HERE / "check_jclaude_batch_doc.py"


def resolve_repo(value: str = "") -> Path:
    if value:
        return Path(value).expanduser().resolve()
    import os

    env = os.environ.get("JCLAUDE_CODE_REPO", "").strip()
    if env:
        return Path(env).expanduser().resolve()
    return DEFAULT_REPO


def command_for_log(cmd: list[str]) -> str:
    """仅脱敏显示命令；返回副本，不改变传给子进程的参数。"""
    display = list(cmd)
    for i, arg in enumerate(display):
        if arg.startswith("--api-key="):
            display[i] = "--api-key=<redacted>"
        elif arg == "--api-key" and i + 1 < len(display):
            display[i + 1] = "<redacted>"
    return " ".join(display)


def run_step(title: str, cmd: list[str], cwd: Path) -> subprocess.CompletedProcess:
    print(f"\n== {title} ==")
    print("  " + command_for_log(cmd))
    cp = subprocess.run(cmd, cwd=str(cwd), capture_output=True, text=True,
                        encoding="utf-8", errors="replace")
    if cp.stdout:
        print(cp.stdout.rstrip())
    if cp.stderr:
        print(cp.stderr.rstrip(), file=sys.stderr)
    return cp


def main(argv: list[str] | None = None) -> int:
    try:
        sys.stdout.reconfigure(encoding="utf-8")
        sys.stderr.reconfigure(encoding="utf-8")
    except Exception:
        pass
    ap = argparse.ArgumentParser(description="jclaude-batch-doc 本地一键流水线")
    ap.add_argument("--batch", type=int, required=True, help="批次号，如 71")
    ap.add_argument("--notes", default="", help="口述要点 md（可省）")
    ap.add_argument("--run-dir", default="", help="运行目录（默认 target/jclaude-batch-doc/<ts>-batchN）")
    ap.add_argument("--repo", default="", help="仓库根（默认脚本所在仓库）")
    ap.add_argument("--api-key", default="", help="方舟 key（默认读 ARK_API_KEY 或 .secrets/ark_api_key.txt）")
    ap.add_argument("--base-url", default="", help="模型 API base（默认方舟 Agent Plan）")
    ap.add_argument("--model", default="", help="模型名（默认 ark-code-latest）")
    ap.add_argument("--max-tokens", type=int, default=16000)
    ap.add_argument("--max-diff", type=int, default=24000)
    ap.add_argument("--date", default="", help="覆盖事实包日期 YYYY-MM-DD")
    ap.add_argument("--draft-file", default="", help="已有初稿路径；给了就不调 LLM")
    a = ap.parse_args(argv)

    repo = resolve_repo(a.repo)
    ts = datetime.now().strftime("%Y%m%d-%H%M%S")
    run_dir = Path(a.run_dir) if a.run_dir else repo / "target" / "jclaude-batch-doc" / f"{ts}-batch{a.batch}"
    if not run_dir.is_absolute():
        run_dir = Path.cwd() / run_dir
    run_dir.mkdir(parents=True, exist_ok=True)
    inp_path = run_dir / "input.json"
    draft_path = run_dir / "draft.md"
    check_path = run_dir / "check.txt"

    input_cmd = [sys.executable, str(INPUT_SCRIPT), "--batch", str(a.batch),
                 "--out", str(inp_path), "--repo", str(repo), "--max-diff", str(a.max_diff)]
    if a.notes:
        input_cmd += ["--notes", a.notes]
    if a.date:
        input_cmd += ["--date", a.date]
    cp = run_step("1/3 组装事实包 input.json", input_cmd, repo)
    if cp.returncode != 0:
        return cp.returncode

    if a.draft_file:
        src = Path(a.draft_file)
        if not src.is_absolute():
            src = Path.cwd() / src
        if not src.exists():
            print(f"draft-file 不存在：{src}", file=sys.stderr)
            return 2
        shutil.copyfile(src, draft_path)
        print(f"\n== 2/3 使用已有初稿 ==\n  {src} -> {draft_path}")
    else:
        draft_cmd = [sys.executable, str(DRAFT_SCRIPT), "--input", str(inp_path),
                     "--out", str(draft_path), "--repo", str(repo),
                     "--max-tokens", str(a.max_tokens)]
        if a.api_key:
            draft_cmd += ["--api-key", a.api_key]
        if a.base_url:
            draft_cmd += ["--base-url", a.base_url]
        if a.model:
            draft_cmd += ["--model", a.model]
        cp = run_step("2/3 生成初稿 draft.md", draft_cmd, repo)
        if cp.returncode != 0:
            return cp.returncode

    check_cmd = [sys.executable, str(CHECK_SCRIPT), "--draft", str(draft_path),
                 "--input", str(inp_path), "--report", str(check_path), "--repo", str(repo)]
    cp = run_step("3/3 校验 18 项", check_cmd, repo)
    print(f"\nrun_dir: {run_dir}")
    if cp.returncode == 0:
        print("下一步：人看 draft.md 后运行 jclaude_batch_accept.py --run " + str(run_dir))
    return cp.returncode


if __name__ == "__main__":
    sys.exit(main())