# -*- coding: utf-8 -*-
import json
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
sys.path.insert(0, str(HERE))

import jclaude_batch_accept as accept  # noqa: E402
from fixtures import make_input, valid_draft  # noqa: E402


class AcceptTest(unittest.TestCase):
    def test_derive_document_name(self):
        inp = make_input()
        name = accept.derive_document_name(valid_draft(), inp)
        self.assertEqual("改进记录-2026-12-25-批次71-流水线迁入仓库", name)
        dashed = valid_draft().replace("流水线迁入仓库", "流水线迁入仓库（试点）")
        self.assertEqual("改进记录-2026-12-25-批次71-流水线迁入仓库", accept.derive_document_name(dashed, inp))
        with self.assertRaises(ValueError):
            accept.derive_document_name("# 错误标题", inp)

    def test_dry_run_and_accept_flow(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            repo = root / "repo"
            run_dir = root / "run"
            (repo / "docs").mkdir(parents=True)
            run_dir.mkdir()
            inp = make_input()
            (run_dir / "input.json").write_text(json.dumps(inp, ensure_ascii=False), encoding="utf-8")
            (run_dir / "draft.md").write_text(valid_draft(), encoding="utf-8")

            self.assertEqual(0, accept.main(["--run", str(run_dir), "--repo", str(repo), "--dry-run"]))
            dest = repo / "docs" / "改进记录-2026-12-25-批次71-流水线迁入仓库.md"
            self.assertFalse(dest.exists())

            self.assertEqual(0, accept.main(["--run", str(run_dir), "--repo", str(repo)]))
            self.assertTrue(dest.exists())
            self.assertEqual(valid_draft(), dest.read_text(encoding="utf-8"))

            with self.assertRaises(SystemExit):
                accept.main(["--run", str(run_dir), "--repo", str(repo)])

    def test_force_keeps_previous_document_when_recheck_fails(self):
        from unittest.mock import patch

        passed = (0, "RESULT: PASS (18/18)")
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            (root / "input.json").write_text(json.dumps(make_input()), encoding="utf-8")
            draft = root / "draft.md"
            draft.write_text(valid_draft(), encoding="utf-8")
            dest = root / "docs" / "review.md"
            dest.parent.mkdir()
            args = ["--run", td, "--repo", td, "--name", "review.md", "--force"]
            for result in [(1, "RESULT: FAIL (17/18)"), (0, ""), (0, "RESULT: FAIL (17/18)")]:
                with self.subTest(result=result), patch.object(accept, "run_check", side_effect=[passed, result]):
                    dest.write_bytes(b"original\r\n")
                    with self.assertRaises(SystemExit):
                        accept.main(args)
                    self.assertEqual(b"original\r\n", dest.read_bytes())
                    self.assertEqual([dest], list(dest.parent.iterdir()))
            self.assertEqual(0, accept.main(args))
            self.assertEqual(draft.read_bytes(), dest.read_bytes())

    def test_concurrent_creation_wins_without_force(self):
        from unittest.mock import patch

        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            (root / "input.json").write_text(json.dumps(make_input()), encoding="utf-8")
            (root / "draft.md").write_text(valid_draft(), encoding="utf-8")
            dest = root / "docs" / "review.md"

            def check(script, draft, inp, report, repo):
                if report is None:
                    dest.write_bytes(b"concurrent")
                return 0, "RESULT: PASS (18/18)"

            with patch.object(accept, "run_check", side_effect=check), self.assertRaises(SystemExit):
                accept.main(["--run", td, "--repo", td, "--name", "review"])
            self.assertEqual(b"concurrent", dest.read_bytes())
            self.assertEqual([dest], list(dest.parent.iterdir()))

    def test_name_must_be_one_portable_file_component(self):
        for name in ("../other", r"sub\other", "C:other", ".md", "  ", "/tmp/other"):
            with self.subTest(name=name), self.assertRaises(ValueError):
                accept.derive_document_name(valid_draft(), make_input(), name)

    def test_rejects_failing_draft(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            repo = root / "repo"
            run_dir = root / "run"
            (repo / "docs").mkdir(parents=True)
            run_dir.mkdir()
            (run_dir / "input.json").write_text(json.dumps(make_input(), ensure_ascii=False), encoding="utf-8")
            (run_dir / "draft.md").write_text(valid_draft().replace("校验 2 例通过", "校验 7 例通过"), encoding="utf-8")
            with self.assertRaises(SystemExit):
                accept.main(["--run", str(run_dir), "--repo", str(repo)])


if __name__ == "__main__":
    unittest.main()