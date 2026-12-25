# -*- coding: utf-8 -*-
import os
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
sys.path.insert(0, str(HERE))

import jclaude_batch_input as inpmod  # noqa: E402
from fixtures import make_input, valid_draft  # noqa: E402


class InputHelpersTest(unittest.TestCase):
    def test_batch_docs_changelog_and_stats(self):
        with tempfile.TemporaryDirectory() as td:
            repo = Path(td)
            (repo / "docs").mkdir()
            (repo / "docs" / "改进记录-2026-12-22-批次66-复核补强.md").write_text("x", encoding="utf-8")
            (repo / "docs" / "改进记录-2026-12-23-批次70-PIT分片基线刷新.md").write_text("y", encoding="utf-8")
            (repo / "docs" / "OPEN-ITEMS.md").write_text("open", encoding="utf-8")
            (repo / "CHANGELOG.md").write_text(
                "# log\n- 其他\n- 流水线迁入（第 71 批）：测试 2 例。\n", encoding="utf-8"
            )
            sure = repo / "target" / "surefire-reports"
            sure.mkdir(parents=True)
            (sure / "A.txt").write_text("Tests run: 3, Failures: 0, Errors: 0, Skipped: 1\n", encoding="utf-8")
            (sure / "B.txt").write_text("Tests run: 2, Failures: 1, Errors: 0, Skipped: 0\n", encoding="utf-8")
            (repo / "src" / "main" / "java").mkdir(parents=True)
            (repo / "src" / "test" / "java").mkdir(parents=True)
            (repo / "src" / "main" / "java" / "A.java").write_text("a\nb\n", encoding="utf-8")
            (repo / "src" / "test" / "java" / "B.java").write_text("c\nd\ne\n", encoding="utf-8")

            self.assertEqual([66, 70], [n for n, _ in inpmod.batch_docs(repo)])
            self.assertIn("第 71 批", inpmod.changelog_entry(repo, 71))
            self.assertEqual(
                {"test_classes": 2, "tests_run": 5, "failures": 1, "errors": 0, "skipped": 1, "passed": 3},
                inpmod.surefire_summary(repo),
            )
            self.assertEqual(
                {"main_files": 1, "main_lines": 2, "test_files": 1, "test_lines": 3},
                inpmod.java_stats(repo),
            )

    def test_resolve_repo_precedence(self):
        with mock.patch.dict(os.environ, {"JCLAUDE_CODE_REPO": r"C:\tmp\repo"}, clear=False):
            self.assertEqual(Path(r"C:\tmp\repo"), inpmod.resolve_repo(""))
            self.assertEqual(Path(r"C:\tmp\explicit"), inpmod.resolve_repo(r"C:\tmp\explicit"))
        with mock.patch.dict(os.environ, {"JCLAUDE_CODE_REPO": ""}, clear=False):
            self.assertEqual(inpmod.DEFAULT_REPO, inpmod.resolve_repo(""))

    def test_default_run_dir_is_ignored_target(self):
        repo = Path(r"C:\repo")
        self.assertEqual(repo / "target" / "jclaude-batch-doc" / "20261225-100000",
                         inpmod.default_run_dir(repo, "20261225-100000"))

    def test_collect_input_with_fake_git(self):
        with tempfile.TemporaryDirectory() as td:
            repo = Path(td)
            (repo / "docs").mkdir()
            (repo / "docs" / "改进记录-2026-12-22-批次70-PIT分片基线刷新.md").write_text("prev", encoding="utf-8")
            (repo / "docs" / "OPEN-ITEMS.md").write_text("open", encoding="utf-8")
            (repo / "CHANGELOG.md").write_text("- 流水线迁入（第 71 批）：测试 2 例。\n", encoding="utf-8")

            def fake_git(_repo, _git_bin, *args):
                if args[0] == "log" and args[1] == "--format=%H|%ad|%s":
                    return "abcdef1234567890|2026-12-25 10:00|feat(workflow): migrate (batch 71)\n1111111|2026-12-22 10:00|prev (batch 70)"
                if args[0] == "log" and args[1] == "-1":
                    return "prev subject"
                if args[0] == "rev-parse":
                    return "1234abc"
                if args[0] == "show" and "-s" in args:
                    return "body"
                if args[0] == "show" and "--stat" in args:
                    return "stat"
                if args[0] == "show" and "--unified=1" in args:
                    return "diff"
                return ""

            with mock.patch.object(inpmod, "_git", side_effect=fake_git):
                data, warnings = inpmod.collect_input(repo, 71, notes="", date_override="", max_diff=100, git_bin="git")
            self.assertEqual(71, data["batch"])
            self.assertEqual("2026-12-25", data["date"])
            self.assertEqual("abcdef1234567890", data["commit"])
            self.assertEqual("1234abc", data["base_sha"])
            self.assertEqual("prev subject", data["base_subject"])
            self.assertIn("第 71 批", data["changelog_entry"])
            self.assertEqual("docs/改进记录-2026-12-22-批次70-PIT分片基线刷新.md", data["prev_doc"])
            self.assertEqual([], warnings)


class FixturesSmokeTest(unittest.TestCase):
    def test_fixture_shapes(self):
        d = make_input()
        self.assertEqual(71, d["batch"])
        self.assertIn("第 71 批", d["changelog_entry"])
        self.assertTrue(valid_draft().startswith("# 第 71 批改进记录："))


if __name__ == "__main__":
    unittest.main()