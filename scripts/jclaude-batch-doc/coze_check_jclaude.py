# -*- coding: utf-8 -*-
"""jclaude-batch-doc-coze 画布 Code 节点用的校验代码（check_jclaude_batch_doc.py 的 Coze Python 移植）。
单独放一个模块，不动 coze_check_code.py。本地可用 run_code(draft, facts) 模拟 Code 节点执行。
"""
JCLAUDE_BATCH_CODE = r'''import json
import re

_FORBIDDEN = ["显著提升", "大幅", "极大", "大大", "明显提升", "更好地", "更优的", "完美"]
_PLACEHOLDERS = ["TODO", "[待补]", "TBD", "待补充"]


def _norm_num(s):
    return s.lstrip("0") or "0"


def _all_numbers(text):
    t = re.sub(r"(?<=\d),(?=\d)", "", text)
    return [_norm_num(m.group(0)) for m in re.finditer(r"\d+(?:\.\d+)?", t)]


def _section(lines, key):
    out = []
    on = False
    for l in lines:
        if l.startswith("## "):
            on = key in l
            continue
        if on:
            out.append(l)
    return "\n".join(out)


def _check(draft, facts):
    try:
        inp = json.loads(facts)
    except Exception:
        inp = {}
    src = facts
    batch = inp.get("batch")
    date = str(inp.get("date", ""))
    lines = draft.splitlines()
    results = []

    def add(rule, ok, detail=""):
        results.append((rule, bool(ok), detail))

    h2 = [l.strip() for l in lines if l.startswith("## ")]
    joined = "\n".join(h2)

    h1 = ""
    for l in lines:
        if l.strip().startswith("# "):
            h1 = l.strip()
            break
    m = re.match(r"^#\s*第\s*" + re.escape(str(batch)) + r"\s*批改进记录\s*[：:]\s*(.+?)\s*$", h1)
    add("J1a 标题格式 # 第 N 批改进记录：主题", bool(m), h1[:80])
    theme = m.group(1) if m else ""
    add("J1b 标题主题长度 4–60", 4 <= len(theme) <= 60, str(len(theme)) + " 字")

    head = "\n".join(lines[:30])
    add("J2a 含日期且与 input 一致", ("**日期**" in head) and (date in head), date)
    base_ok = False
    for l in lines[:30]:
        if "**基线**" in l:
            for tk in re.findall(r"`([^`\n]{5,40})`", l):
                if re.fullmatch(r"[0-9a-f]{5,40}", tk) and tk in src:
                    base_ok = True
    add("J2b 含基线（反引号 sha 在 input 里）", base_ok, "")
    add("J2c 含主题行", "**主题**" in head, "")

    add("J3a H2 数量 3–8", 3 <= len(h2) <= 8, str(len(h2)) + " 节")
    add("J3b 有『背景』节", "背景" in joined, "")
    add("J3c 有『改动』节", "改动" in joined, "")
    add("J3d 有『验证』节", "验证" in joined, "")
    add("J3e 有『兼容性/剩余/未处理』之一", any(k in joined for k in ("兼容性", "剩余", "未处理", "残余", "未决", "遗留")), "")

    n_items = len([l for l in lines if re.match(r"^\s*(?:[-*+]\s+|\d+[.、)]\s*)", l)])
    add("J4a 列表项 ≥8", n_items >= 8, str(n_items) + " 条")
    n_ticks = len(set(re.findall(r"`([^`\n]{1,80})`", draft)))
    add("J4b 反引号标识 ≥5", n_ticks >= 5, str(n_ticks) + " 个")

    src_nums = set(_all_numbers(src))
    body_lines = [l for l in lines if not l.startswith("#")]
    bad_nums = sorted([n for n in set(_all_numbers("\n".join(body_lines))) if n not in src_nums])
    add("J5 数字白名单", len(bad_nums) == 0, ("未在输入中找到：" + ", ".join(bad_nums[:20])) if bad_nums else "")

    ticks = re.findall(r"`([^`\n]{2,80})`", draft)
    bad_tick = []
    for t in ticks:
        is_path = bool(re.search(r"\.(java|md|json|xml|yml|yaml|sh|bat|txt|jar)\b", t)) \
            or t.startswith(("src/", "docs/", "scripts/", "target/", "tests/")) \
            or ("/" in t and not t.startswith("/") and " " not in t)
        if not is_path:
            continue
        if t in src:
            continue
        parts = [x for x in t.replace("\\", "/").split("/") if x]
        if parts and all(x in src for x in parts):
            continue
        if parts and parts[-1] in src:
            continue
        bad_tick.append(t)
    add("J6 路径白名单", len(bad_tick) == 0, ("未在输入中找到：" + ", ".join(sorted(set(bad_tick))[:15])) if bad_tick else "")

    hit = [w for w in _FORBIDDEN if w in draft]
    add("J7a 禁不可判定词", len(hit) == 0, ",".join(hit))
    ph = [w for w in _PLACEHOLDERS if w in draft]
    add("J8 无 TODO/待补", len(ph) == 0, ",".join(ph))
    add("J9a 篇幅 800–8000 字", 800 <= len(draft) <= 8000, str(len(draft)) + " 字")

    sv = _section(lines, "验证")
    ok10 = bool(re.search(r"\d+\s*(例|条|%|％|个)", sv)) or ("覆盖率" in sv and re.search(r"\d", sv) is not None)
    add("J10 验证节含数字（例/条/%/覆盖率）", ok10, "")

    n_fail = 0
    out = []
    for rule, ok, detail in results:
        if not ok:
            n_fail += 1
        out.append(("[PASS] " if ok else "[FAIL] ") + rule + ((" — " + detail) if detail else ""))
    out.append("\nRESULT: " + ("PASS" if n_fail == 0 else "FAIL") + " (" + str(len(results) - n_fail) + "/" + str(len(results)) + ")")
    return {"passed": "PASS" if n_fail == 0 else "FAIL", "report": "\n".join(out)}


async def main(args: Args) -> Output:
    params = args.params
    res = _check(params["draft"], params["facts"])
    ret: Output = {"passed": res["passed"], "report": res["report"]}
    return ret
'''


def run_code(draft, facts):
    """本地模拟 Coze Code 节点执行（Args / Output 是 Coze runner 注入的）。"""
    import asyncio

    class Args:
        pass

    a = Args()
    a.params = {"draft": draft, "facts": facts}
    ns = {"Args": Args, "Output": dict}
    exec(JCLAUDE_BATCH_CODE, ns)
    return asyncio.run(ns["main"](a))