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