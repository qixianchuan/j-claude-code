#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""jclaude-batch-doc 第 3 步：对改进记录初稿做 18 项可判定校验。

用法：
  python check_jclaude_batch_doc.py --draft <run>/draft.md --input <run>/input.json
         [--report <run>/check.txt] [--repo <j-claude-code>]

退出码：0 = 全过；1 = 有 FAIL。
输出：[PASS]/[FAIL] 行 + RESULT: PASS (x/y) / RESULT: FAIL (x/y)。
"""
from __future__ import annotations

import argparse
import json
import re
import sys
from pathlib import Path

DEFAULT_REPO = Path(__file__).resolve().parents[2]
FORBIDDEN = ["显著提升", "大幅", "极大", "大大", "明显提升", "更好地", "更优的", "完美"]
PLACEHOLDERS = ["TODO", "[待补]", "TBD", "待补充"]


def resolve_repo(value: str = "") -> Path:
    if value:
        return Path(value).expanduser().resolve()
    import os

    env = os.environ.get("JCLAUDE_CODE_REPO", "").strip()
    if env:
        return Path(env).expanduser().resolve()
    return DEFAULT_REPO


def norm_num(s: str) -> str:
    return s.lstrip("0") or "0"


def all_numbers(text: str) -> list[str]:
    """提取数字；千分位逗号先去掉：32,539 与 32539 视为同一个数。"""
    t = re.sub(r"(?<=\d),(?=\d)", "", text)
    return [norm_num(m.group(0)) for m in re.finditer(r"\d+(?:\.\d+)?", t)]


def section(lines: list[str], key: str) -> str:
    out: list[str] = []
    on = False
    for line in lines:
        if line.startswith("## "):
            on = key in line
            continue
        if on:
            out.append(line)
    return "\n".join(out)


def check_draft(draft: str, inp: dict, repo: Path | None = None) -> list[tuple[str, bool, str]]:
    """执行 18 项校验，返回 [(规则名, 是否通过, 详情)]。"""
    repo = repo or DEFAULT_REPO
    src = json.dumps(inp, ensure_ascii=False)
    batch = inp.get("batch")
    date = str(inp.get("date", ""))
    lines = draft.splitlines()
    results: list[tuple[str, bool, str]] = []

    def add(rule: str, ok: bool, detail: str = "") -> None:
        results.append((rule, bool(ok), detail))

    h2 = [line.strip() for line in lines if line.startswith("## ")]
    joined = "\n".join(h2)

    # J1 标题
    h1 = next((line for line in lines if line.strip().startswith("# ")), "").strip()
    m = re.match(rf"^#\s*第\s*{re.escape(str(batch))}\s*批改进记录\s*[：:]\s*(.+?)\s*$", h1)
    add("J1a 标题格式 # 第 N 批改进记录：主题", bool(m), h1[:80])
    theme = m.group(1) if m else ""
    add("J1b 标题主题长度 4–60", 4 <= len(theme) <= 60, f"{len(theme)} 字")

    # J2 meta 三件套
    head = "\n".join(lines[:30])
    add("J2a 含日期且与 input 一致", ("**日期**" in head) and (date in head), date)
    base_ok = False
    for line in lines[:30]:
        if "**基线**" in line:
            for token in re.findall(r"`([^`\n]{5,40})`", line):
                if re.fullmatch(r"[0-9a-f]{5,40}", token) and token in src:
                    base_ok = True
    add("J2b 含基线（反引号 sha 在 input 里）", base_ok, "")
    add("J2c 含主题行", "**主题**" in head, "")

    # J3 骨架
    add("J3a H2 数量 3–8", 3 <= len(h2) <= 8, f"{len(h2)} 节")
    add("J3b 有『背景』节", "背景" in joined, "")
    add("J3c 有『改动』节", "改动" in joined, "")
    add("J3d 有『验证』节", "验证" in joined, "")
    add(
        "J3e 有『兼容性/剩余/未处理』之一",
        any(k in joined for k in ("兼容性", "剩余", "未处理", "残余", "未决", "遗留")),
        "",
    )

    # J4 列表 / 反引号标识
    n_items = len([line for line in lines if re.match(r"^\s*(?:[-*+]\s+|\d+[.、)]\s*)", line)])
    add("J4a 列表项 ≥8", n_items >= 8, f"{n_items} 条")
    n_ticks = len(set(re.findall(r"`([^`\n]{1,80})`", draft)))
    add("J4b 反引号标识 ≥5", n_ticks >= 5, f"{n_ticks} 个")

    # J5 数字白名单
    src_nums = set(all_numbers(src))
    body_lines = [line for line in lines if not line.startswith("#")]
    bad_nums = sorted({n for n in all_numbers("\n".join(body_lines)) if n not in src_nums},
                      key=lambda x: (len(x), x))
    add("J5 数字白名单", len(bad_nums) == 0,
        "未在输入中找到：" + ", ".join(bad_nums[:20]) if bad_nums else "")

    # J6 路径白名单
    ticks = re.findall(r"`([^`\n]{2,80})`", draft)
    bad_tick: list[str] = []
    for token in ticks:
        is_path = bool(re.search(r"\.(java|md|json|xml|yml|yaml|sh|bat|txt|jar)\b", token)) \
            or token.startswith(("src/", "docs/", "scripts/", "target/", "tests/")) \
            or ("/" in token and not token.startswith("/") and " " not in token)
        if not is_path:
            continue
        if token in src:
            continue
        try:
            if (repo / token).exists():
                continue
        except Exception:
            pass
        parts = [x for x in token.replace("\\", "/").split("/") if x]
        if parts and all(x in src for x in parts):
            continue
        if parts and parts[-1] in src:
            continue
        bad_tick.append(token)
    add("J6 路径白名单", len(bad_tick) == 0,
        "未在输入/磁盘找到：" + ", ".join(sorted(set(bad_tick))[:15]) if bad_tick else "")

    # J7 禁词
    hit = [w for w in FORBIDDEN if w in draft]
    add("J7a 禁不可判定词", len(hit) == 0, ",".join(hit))

    # J8 占位符
    ph = [w for w in PLACEHOLDERS if w in draft]
    add("J8 无 TODO/待补", len(ph) == 0, ",".join(ph))

    # J9 篇幅
    add("J9a 篇幅 800–8000 字", 800 <= len(draft) <= 8000, f"{len(draft)} 字")

    # J10 验证节要有数字
    sv = section(lines, "验证")
    ok10 = bool(re.search(r"\d+\s*(例|条|%|％|个)", sv)) or (
        "覆盖率" in sv and re.search(r"\d", sv) is not None
    )
    add("J10 验证节含数字（例/条/%/覆盖率）", ok10, "")
    return results


def render_report(results: list[tuple[str, bool, str]]) -> str:
    n_fail = 0
    out_lines: list[str] = []
    for rule, ok, detail in results:
        flag = "PASS" if ok else "FAIL"
        if not ok:
            n_fail += 1
        out_lines.append(f"[{flag}] {rule}" + (f" — {detail}" if detail else ""))
    out_lines.append(f"\nRESULT: {'PASS' if n_fail == 0 else 'FAIL'} ({len(results) - n_fail}/{len(results)})")
    return "\n".join(out_lines)


def main(argv: list[str] | None = None) -> int:
    try:
        sys.stdout.reconfigure(encoding="utf-8")
    except Exception:
        pass
    ap = argparse.ArgumentParser(description="校验 jclaude-batch-doc 改进记录初稿（18 项）")
    ap.add_argument("--draft", required=True)
    ap.add_argument("--input", required=True)
    ap.add_argument("--report", default="")
    ap.add_argument("--repo", default="", help="仓库根（默认脚本所在仓库）")
    a = ap.parse_args(argv)

    draft = Path(a.draft).read_text(encoding="utf-8", errors="replace")
    inp = json.loads(Path(a.input).read_text(encoding="utf-8"))
    results = check_draft(draft, inp, resolve_repo(a.repo))
    report = render_report(results)
    print(report)
    if a.report:
        report_path = Path(a.report)
        report_path.parent.mkdir(parents=True, exist_ok=True)
        report_path.write_text(report + "\n", encoding="utf-8")
    return 0 if results and all(ok for _, ok, _ in results) else 1


if __name__ == "__main__":
    sys.exit(main())