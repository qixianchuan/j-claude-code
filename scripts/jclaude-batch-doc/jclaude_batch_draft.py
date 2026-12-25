#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""jclaude-batch-doc 第 2 步（本地版）：input.json → 火山方舟 Agent Plan → draft.md。

用法：
  python jclaude_batch_draft.py --input <run>/input.json --out <run>/draft.md
         [--api-key ark-...] [--repo <j-claude-code>]

API key 取值顺序：--api-key > 环境变量 ARK_API_KEY > 仓库 .secrets/ark_api_key.txt
（与 Coze 画布 jclaude-batch-doc-coze 使用同一套 SYSTEM_PROMPT）。
"""
from __future__ import annotations

import argparse
import json
import os
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

DEFAULT_REPO = Path(__file__).resolve().parents[2]
DEFAULT_BASE = "https://ark.cn-beijing.volces.com/api/plan/v3"
DEFAULT_MODEL = "ark-code-latest"


def resolve_repo(value: str = "") -> Path:
    if value:
        return Path(value).expanduser().resolve()
    env = os.environ.get("JCLAUDE_CODE_REPO", "").strip()
    if env:
        return Path(env).expanduser().resolve()
    return DEFAULT_REPO


def key_file(repo: Path) -> Path:
    override = os.environ.get("JCLAUDE_BATCH_ARK_KEY_FILE", "").strip()
    if override:
        return Path(override).expanduser()
    return repo / ".secrets" / "ark_api_key.txt"


def default_api_key(repo: Path) -> str:
    k = os.environ.get("ARK_API_KEY", "").strip()
    if k:
        return k
    kf = key_file(repo)
    if kf.exists():
        return kf.read_text(encoding="utf-8").strip()
    return ""


SYSTEM_PROMPT = """你是 j-claude-code 项目（Java 终端 AI 编程助手）的「改进记录」撰写助手。给你一批的「事实包」（JSON），写一篇《改进记录》的 Markdown 初稿。

## 事实纪律（最重要）
- 只能用事实包里出现过的事实、数字、路径、类名、方法名、提交号。
  - 数字（测试例数、覆盖率、批号、日期等）必须能在事实包文本里原样找到；找不到就换一种说法或不写。
  - 反引号里的路径（带 / 或带 .java / .md 等后缀）必须能在事实包的 git_stat / diff_excerpt / operator_notes 里找到原样写法，不要自造路径。
- 字段分工：
  - operator_notes = 本批口述要点（有就优先用）；
  - changelog_entry / commit_subject / commit_body / git_stat / diff_excerpt = 事实佐证；
  - prev_doc_text = 上一批改进记录，**只当格式样张**，里面的事实不要搬到本批。
- 不要写「显著提升」「大幅」「极大」「大大」「明显提升」「更优」「完美」这类不可判定词；不要写事实包里没有的因果。
- 不要出现 TODO / [待补] / TBD / 占位 / 待补充。

## 格式（照 prev_doc_text 的体例）
1. 第一行：`# 第 <batch> 批改进记录：<主题>（<副题>）`（batch 取事实包 batch 字段原样值；冒号用中文全角「：」；主题+副题合计 4–60 字）
2. 紧跟 3–4 行 meta bullet（每行以 `- **xxx**：` 开头）：
   - `- **日期**：<date>`（date 取事实包 date 字段原样值）
   - `- **基线**：`<base_sha>`（第 <batch-1> 批，…）`（base_sha 取事实包 base_sha 字段原样值，反引号里只放 sha）
   - `- **主题**：<一句话>`
3. 正文 3–6 个 `## ` 小节，按此顺序：
   - `## 背景`：为什么做这一批（1 段）
   - `## 改动`：用编号列表 `1. **小标题**` + 子 bullet，逐项写清改了什么；类名 / 方法 / 字段用反引号包起来
   - `## 兼容性`（本批若没有兼容性影响可省略）
   - `## 验证`：写测试数字 / 覆盖率（只用事实包里的数字，必须出现「N 例」或「%」或「覆盖率」）
   - `## 剩余`（或 `## 未处理（明确保留）`）：列仍挂着的项
4. 全文列表项 ≥ 8 条；反引号代码标识 ≥ 5 个；篇幅 800–8000 字。
5. 只输出 markdown 正文，不要任何解释、前言或后缀。"""


def build_messages(inp: dict) -> list[dict]:
    user = json.dumps(inp, ensure_ascii=False)
    return [
        {"role": "system", "content": SYSTEM_PROMPT},
        {
            "role": "user",
            "content": "这是本批的事实包：\n" + user + "\n\n请按上面的格式与事实纪律，直接输出 Markdown 初稿正文。",
        },
    ]


def call_ark(messages, base_url, model, api_key, max_tokens, temperature, timeout):
    body = {
        "model": model,
        "messages": messages,
        "temperature": temperature,
        "max_tokens": max_tokens,
        "stream": False,
    }
    req = urllib.request.Request(
        base_url.rstrip("/") + "/chat/completions",
        data=json.dumps(body, ensure_ascii=False).encode("utf-8"),
        headers={"Content-Type": "application/json", "Authorization": "Bearer " + api_key},
        method="POST",
    )
    t0 = time.time()
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            payload = json.loads(r.read().decode("utf-8", "replace"))
    except urllib.error.HTTPError as e:
        detail = e.read().decode("utf-8", "replace")[:800]
        raise RuntimeError(f"HTTP {e.code} from Ark: {detail}")
    dt = time.time() - t0
    ch = payload["choices"][0]
    msg = ch["message"]
    content = msg.get("content") or ""
    return (
        content,
        dt,
        payload.get("usage", {}),
        msg.get("reasoning_content") or "",
        ch.get("finish_reason", ""),
    )


def generate_draft(inp: dict, api_key: str, base_url: str = DEFAULT_BASE, model: str = DEFAULT_MODEL,
                   max_tokens: int = 16000, temperature: float = 0.3, timeout: int = 300,
                   attempts: int = 2) -> tuple[str, dict]:
    """调用方舟生成初稿；返回 (content, meta)。"""
    attempts = max(1, attempts)
    last_err: Exception | None = None
    content = dt = usage = reasoning = finish = None
    cur_max = max_tokens
    for attempt in range(1, attempts + 1):
        try:
            content, dt, usage, reasoning, finish = call_ark(
                build_messages(inp), base_url, model, api_key, cur_max, temperature, timeout
            )
            if finish == "length" or usage.get("completion_tokens", 0) >= cur_max:
                raise RuntimeError(
                    f"hit max_tokens={cur_max}（finish={finish}，completion={usage.get('completion_tokens')}）→ 可能被截断"
                )
            last_err = None
            break
        except Exception as e:  # noqa: BLE001
            last_err = e
            print(f"attempt {attempt} failed: {e}", file=sys.stderr)
            if attempt < attempts:
                cur_max = min(cur_max * 2, 64000)
                print(f"  → retry with max_tokens={cur_max}", file=sys.stderr)
                time.sleep(3)
    if last_err is not None or content is None or dt is None or usage is None:
        raise RuntimeError(f"Ark call failed after {attempts} attempts: {last_err}")
    meta = {
        "model": model,
        "base_url": base_url,
        "seconds": round(dt, 1),
        "usage": usage,
        "chars": len(content.strip()),
        "finish_reason": finish,
        "has_reasoning": bool(reasoning),
    }
    return content.strip(), meta


def main(argv: list[str] | None = None) -> int:
    try:
        sys.stdout.reconfigure(encoding="utf-8")
    except Exception:
        pass
    ap = argparse.ArgumentParser(description="jclaude-batch-doc 本地初稿（火山方舟）")
    ap.add_argument("--input", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--api-key", default="")
    ap.add_argument("--base-url", default=DEFAULT_BASE)
    ap.add_argument("--model", default=DEFAULT_MODEL)
    ap.add_argument("--max-tokens", type=int, default=16000)
    ap.add_argument("--temperature", type=float, default=0.3)
    ap.add_argument("--timeout", type=int, default=300)
    ap.add_argument("--attempts", type=int, default=2)
    ap.add_argument("--repo", default="", help="仓库根（默认脚本所在仓库）")
    a = ap.parse_args(argv)

    repo = resolve_repo(a.repo)
    api_key = a.api_key or default_api_key(repo)
    if not api_key:
        raise SystemExit("缺 API key：--api-key / 环境变量 ARK_API_KEY / 仓库 .secrets/ark_api_key.txt")

    inp = json.loads(Path(a.input).read_text(encoding="utf-8"))
    content, meta = generate_draft(
        inp, api_key, a.base_url, a.model, a.max_tokens, a.temperature, a.timeout, a.attempts
    )
    out = Path(a.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(content + "\n", encoding="utf-8")
    (out.parent / (out.stem + ".meta.json")).write_text(
        json.dumps(meta, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    print(f"draft -> {out}")
    print(f"  {meta['seconds']:.1f}s | {meta['chars']} chars | usage={meta['usage']}")
    return 0


if __name__ == "__main__":
    sys.exit(main())