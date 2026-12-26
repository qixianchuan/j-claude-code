# -*- coding: utf-8 -*-
import io
import json
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
SCRIPTS = HERE.parent
sys.path.insert(0, str(SCRIPTS))
sys.path.insert(0, str(HERE))

import jclaude_batch_input as inpmod  # noqa: E402
import jclaude_batch_accept as accept  # noqa: E402


def _git(repo: Path, git_bin: str, *args: str) -> str:
    cp = subprocess.run(
        [git_bin, "-c", "safe.directory=*", "-C", str(repo), *args],
        capture_output=True, text=True, encoding="utf-8", errors="replace",
    )
    if cp.returncode != 0:
        raise RuntimeError(cp.stderr)
    return cp.stdout.strip()


from unittest import mock  # noqa: E402

import run_jclaude_batch_doc as runmod  # noqa: E402


class RunnerOutputTest(unittest.TestCase):
    def test_command_log_redacts_api_key_but_forwards_it(self):
        api_key = "r75-fake-key-not-a-credential"
        result = subprocess.CompletedProcess([], 0, stdout="", stderr="")
        with tempfile.TemporaryDirectory() as td, \
                mock.patch.object(runmod.subprocess, "run", return_value=result) as step, \
                mock.patch("sys.stdout", new_callable=io.StringIO) as printed:
            rc = runmod.main(["--batch", "71", "--repo", td, "--api-key", api_key])
        self.assertEqual(0, rc)
        self.assertEqual(3, step.call_count)
        text = printed.getvalue()
        self.assertNotIn(api_key, text)
        self.assertIn("--api-key <redacted>", text)
        draft_cmd = step.call_args_list[1].args[0]
        self.assertEqual(api_key, draft_cmd[draft_cmd.index("--api-key") + 1])


class RunnerEndToEndTest(unittest.TestCase):
    def test_one_click_with_existing_draft_then_accept(self):
        git_bin = inpmod.find_git()
        if not shutil.which(git_bin) and not Path(git_bin).exists():
            self.skipTest("git not available")
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            repo = root / "repo"
            (repo / "docs").mkdir(parents=True)
            (repo / "src" / "main" / "java").mkdir(parents=True)
            (repo / "docs" / "README.md").write_text("docs", encoding="utf-8")
            (repo / "docs" / "OPEN-ITEMS.md").write_text("open items", encoding="utf-8")
            prev = repo / "docs" / "改进记录-2026-12-22-批次70-示例.md"
            prev.write_text("prev", encoding="utf-8")
            (repo / "CHANGELOG.md").write_text("- 流水线迁入（第 71 批）：测试 2 例。\n", encoding="utf-8")
            (repo / "src" / "main" / "java" / "A.java").write_text("class A {}\n", encoding="utf-8")
            _git(repo, git_bin, "init")
            _git(repo, git_bin, "config", "user.email", "test@example.com")
            _git(repo, git_bin, "config", "user.name", "Test")
            _git(repo, git_bin, "add", ".")
            _git(repo, git_bin, "commit", "-m", "init")
            (repo / "src" / "main" / "java" / "A.java").write_text("class A { int x; }\n", encoding="utf-8")
            _git(repo, git_bin, "add", ".")
            _git(repo, git_bin, "commit", "-m", "feat(workflow): migrate pipeline (batch 71)")
            base_sha = _git(repo, git_bin, "rev-parse", "--short", "HEAD^")

            draft = f"""# 第 71 批改进记录：流水线迁入仓库

- **日期**：2026-12-25
- **基线**：`{base_sha}`（第 70 批，样例）
- **主题**：验证仓库内流水线脚本

## 背景

这一批把改进记录流水线迁入仓库，方便本地执行与跨机器复用。此前脚本散落在外部工作目录，路径写死在本机用户名下，换一台机器就要逐项修改。迁入后仓库自带事实包、初稿生成、校验和落盘四个环节，默认产物写入被忽略的构建目录，不污染工作区，也不改变现有 Java 主流程。交接时只要按照说明准备模型密钥和仓库路径，就能在别的电脑上复跑同一套流程，避免每次都重新翻找旧命令和脚本位置。

## 改动

- 新增事实包脚本，读取 `docs/README.md` 与 `src/main/java/A.java` 的变更。
- 读取 `docs/OPEN-ITEMS.md` 的摘要，保留 `CHANGELOG.md` 的条目。
- 读取上一批样张 `docs/改进记录-2026-12-22-批次70-示例.md`，只作为格式参考。
- 输出事实包文件，并把初稿写到运行目录，便于回放与复核。
- 校验脚本对标题、日期、基线、章节、列表、数字和路径做检查。
- 落盘脚本先复核校验结果，再写入文档目录。
- 提供本地一键入口，支持直接复用已有初稿。
- 支持通过环境变量传入模型密钥，不把密钥写入仓库。
- 支持在临时目录保存运行产物，避免污染工作区。
- 文档写明跨机器执行步骤与校验口径。
- 运行目录保留事实包、初稿与校验报告，方便人工确认。
- 所有路径都从仓库根解析，不依赖固定盘符或用户名。
- 输出提示会列出下一步落盘命令，减少手工拼路径。

## 验证

- 本地一键入口完成事实包组装与校验。
- 校验 2 例通过，输出 `RESULT: PASS`。
- 所有路径均在仓库内可解析。
- 校验报告写入运行目录。
- 文档索引链接可解析，脚本说明与实现在同一目录。
- 未改动 Java 生产代码，测试集合保持原样。

## 剩余

- 后续可补充更多边界用例。
"""
            draft_path = root / "draft.md"
            draft_path.write_text(draft, encoding="utf-8")
            run_dir = root / "run"
            cp = subprocess.run(
                [sys.executable, str(SCRIPTS / "run_jclaude_batch_doc.py"),
                 "--batch", "71", "--repo", str(repo), "--run-dir", str(run_dir),
                 "--draft-file", str(draft_path), "--date", "2026-12-25"],
                capture_output=True, text=True, encoding="utf-8", errors="replace",
            )
            self.assertEqual(0, cp.returncode, cp.stdout + cp.stderr)
            report = (run_dir / "check.txt").read_text(encoding="utf-8")
            self.assertIn("RESULT: PASS (18/18)", report)
            data = json.loads((run_dir / "input.json").read_text(encoding="utf-8"))
            self.assertEqual(71, data["batch"])
            self.assertEqual("feat(workflow): migrate pipeline (batch 71)", data["commit_subject"])

            self.assertEqual(0, accept.main(["--run", str(run_dir), "--repo", str(repo)]))
            dest = repo / "docs" / "改进记录-2026-12-25-批次71-流水线迁入仓库.md"
            self.assertTrue(dest.exists())


if __name__ == "__main__":
    unittest.main()