# -*- coding: utf-8 -*-
import re
import sys
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
sys.path.insert(0, str(HERE))

import check_jclaude_batch_doc as checker  # noqa: E402
import coze_check_jclaude  # noqa: E402
from fixtures import make_input, valid_draft  # noqa: E402


def failed_rules(draft: str, inp: dict) -> list[str]:
    return [rule for rule, ok, _ in checker.check_draft(draft, inp) if not ok]


class CheckDraftTest(unittest.TestCase):
    def setUp(self):
        self.inp = make_input()
        self.draft = valid_draft()

    def test_cli_failure_does_not_depend_on_detail_text(self):
        from unittest.mock import patch

        results = [("sample", False, "RESULT: PASS")]
        with patch.object(checker, "check_draft", return_value=results), \
                patch.object(checker.json, "loads", return_value=self.inp):
            self.assertEqual(1, checker.main(["--draft", __file__, "--input", __file__]))

    def test_valid_draft_passes_all_18_rules(self):
        results = checker.check_draft(self.draft, self.inp)
        self.assertEqual(18, len(results))
        self.assertEqual([], [r for r, ok, _ in results if not ok])
        self.assertIn("RESULT: PASS (18/18)", checker.render_report(results))

    def test_title_rules(self):
        bad = self.draft.replace("# 第 71 批改进记录：流水线迁入仓库", "# 第 72 批改进记录：流水线迁入仓库")
        self.assertIn("J1a 标题格式 # 第 N 批改进记录：主题", failed_rules(bad, self.inp))
        short = self.draft.replace("流水线迁入仓库", "迁入")
        self.assertIn("J1b 标题主题长度 4–60", failed_rules(short, self.inp))

    def test_meta_rules(self):
        self.assertIn("J2a 含日期且与 input 一致", failed_rules(self.draft.replace("2026-12-25", "2026-12-24"), self.inp))
        self.assertIn("J2b 含基线（反引号 sha 在 input 里）", failed_rules(self.draft.replace("`1234abc`", "`fffffff`"), self.inp))
        self.assertIn("J2c 含主题行", failed_rules(self.draft.replace("- **主题**", "- 主题"), self.inp))

    def test_skeleton_rules(self):
        self.assertIn("J3b 有『背景』节", failed_rules(self.draft.replace("## 背景", "## 引言"), self.inp))
        self.assertIn("J3c 有『改动』节", failed_rules(self.draft.replace("## 改动", "## 变更"), self.inp))
        self.assertIn("J3d 有『验证』节", failed_rules(self.draft.replace("## 验证", "## 测试"), self.inp))
        self.assertIn("J3e 有『兼容性/剩余/未处理』之一", failed_rules(self.draft.replace("## 剩余", "## 备注"), self.inp))
        self.assertIn("J3a H2 数量 3–8", failed_rules("## 背景\n## 改动\n## 验证\n## 剩余\n## A\n## B\n## C\n## D\n## E" + self.draft, self.inp))

    def test_list_and_backtick_rules(self):
        lines = [line for line in self.draft.splitlines()
                 if not re.match(r"^\s*(?:[-*+]\s+|\d+[.、)]\s*)", line) or line.startswith("- **")]
        self.assertIn("J4a 列表项 ≥8", failed_rules("\n".join(lines), self.inp))
        stripped = self.draft.replace("`", "")
        self.assertIn("J4b 反引号标识 ≥5", failed_rules(stripped, self.inp))

    def test_number_whitelist(self):
        failed = failed_rules(self.draft.replace("校验 2 例通过", "校验 7 例通过"), self.inp)
        self.assertIn("J5 数字白名单", failed)

    def test_path_whitelist(self):
        bad = self.draft.replace("`docs/README.md`", "`docs/UNKNOWN_FILE.md`")
        failed = failed_rules(bad, self.inp)
        self.assertIn("J6 路径白名单", failed)

    def test_forbidden_and_placeholder(self):
        self.assertIn("J7a 禁不可判定词", failed_rules(self.draft.replace("后续可补充更多边界测试", "后续可显著提升边界测试"), self.inp))
        self.assertIn("J8 无 TODO/待补", failed_rules(self.draft.replace("后续可补充更多边界测试", "后续可补充 TODO"), self.inp))

    def test_length_and_validation_number(self):
        self.assertIn("J9a 篇幅 800–8000 字", failed_rules("太短", self.inp))
        no_number = self.draft.replace("校验 2 例通过，输出 `RESULT: PASS`。", "校验全部通过。")
        self.assertIn("J10 验证节含数字（例/条/%/覆盖率）", failed_rules(no_number, self.inp))

    def test_coze_code_checker_parity(self):
        # Coze Code 节点不检查磁盘，所以测试路径都放在 input 的 diff_excerpt 中。
        valid = coze_check_jclaude.run_code(self.draft, __import__("json").dumps(self.inp, ensure_ascii=False))
        self.assertEqual("PASS", valid["passed"])
        self.assertIn("RESULT: PASS (18/18)", valid["report"])

        bad_draft = self.draft.replace("校验 2 例通过", "校验 7 例通过")
        local = checker.check_draft(bad_draft, self.inp)
        coze = coze_check_jclaude.run_code(bad_draft, __import__("json").dumps(self.inp, ensure_ascii=False))
        self.assertEqual("FAIL", coze["passed"])
        self.assertEqual(
            sum(1 for _, ok, _ in local if not ok),
            coze["report"].count("[FAIL]"),
        )


if __name__ == "__main__":
    unittest.main()