# -*- coding: utf-8 -*-
import json
import os
import sys
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from unittest import mock

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
sys.path.insert(0, str(HERE))

import jclaude_batch_draft as draftmod  # noqa: E402
from fixtures import make_input  # noqa: E402


class _Handler(BaseHTTPRequestHandler):
    calls: list[dict] = []
    responses: list[dict] = []

    def do_POST(self):  # noqa: N802
        length = int(self.headers.get("Content-Length", "0"))
        body = json.loads(self.rfile.read(length).decode("utf-8"))
        type(self).calls.append(body)
        payload = type(self).responses.pop(0) if type(self).responses else {
            "choices": [{"message": {"content": "# 第 71 批改进记录：x"}, "finish_reason": "stop"}],
            "usage": {"completion_tokens": 5},
        }
        out = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(out)))
        self.end_headers()
        self.wfile.write(out)

    def log_message(self, *_args):
        pass


class DraftTest(unittest.TestCase):
    def setUp(self):
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), _Handler)
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        self.base = f"http://127.0.0.1:{self.server.server_port}"
        _Handler.calls = []
        _Handler.responses = []

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()

    def test_build_messages_contains_facts(self):
        inp = make_input()
        msgs = draftmod.build_messages(inp)
        self.assertEqual(2, len(msgs))
        self.assertIn("第 71 批", msgs[1]["content"])
        self.assertIn("事实纪律", draftmod.SYSTEM_PROMPT)

    def test_generate_draft_success(self):
        content, meta = draftmod.generate_draft(make_input(), "key", base_url=self.base, attempts=1)
        self.assertEqual("# 第 71 批改进记录：x", content)
        self.assertEqual(5, meta["usage"]["completion_tokens"])
        self.assertEqual(1, len(_Handler.calls))
        self.assertEqual(2, len(_Handler.calls[0]["messages"]))

    def test_generate_draft_retries_on_length(self):
        _Handler.responses = [
            {"choices": [{"message": {"content": "short"}, "finish_reason": "length"}], "usage": {"completion_tokens": 100}},
            {"choices": [{"message": {"content": "full"}, "finish_reason": "stop"}], "usage": {"completion_tokens": 150}},
        ]
        with mock.patch.object(draftmod.time, "sleep", return_value=None):
            content, meta = draftmod.generate_draft(make_input(), "key", base_url=self.base, max_tokens=100, attempts=2)
        self.assertEqual("full", content)
        self.assertEqual(2, len(_Handler.calls))
        self.assertEqual(100, _Handler.calls[0]["max_tokens"])
        self.assertEqual(200, _Handler.calls[1]["max_tokens"])

    def test_retry_signals_are_independent(self):
        for reason, count in [("length", 50), ("stop", 100)]:
            responses = [("short", 0, {"completion_tokens": count}, "", reason),
                         ("full", 0, {}, "", "stop")]
            with self.subTest(reason=reason), mock.patch.object(draftmod, "call_ark", side_effect=responses) as call, \
                    mock.patch.object(draftmod.time, "sleep"):
                text, _ = draftmod.generate_draft(make_input(), "fake-key", max_tokens=100)
                self.assertEqual("full", text)
                self.assertEqual([100, 200], [c.args[4] for c in call.call_args_list])

    def test_generate_draft_does_not_retry_auth_error(self):
        failure = RuntimeError("HTTP 401 Unauthorized: invalid credential")
        with mock.patch.object(draftmod, "call_ark", side_effect=failure) as call, \
                mock.patch.object(draftmod.time, "sleep", return_value=None) as sleep:
            with self.assertRaisesRegex(RuntimeError, "HTTP 401"):
                draftmod.generate_draft(make_input(), "fake-key", max_tokens=100, attempts=2)
        self.assertEqual(1, call.call_count)
        sleep.assert_not_called()

    def test_default_api_key_precedence(self):
        with tempfile.TemporaryDirectory() as td:
            repo = Path(td)
            (repo / ".secrets").mkdir()
            (repo / ".secrets" / "ark_api_key.txt").write_text("file-key", encoding="utf-8")
            with mock.patch.dict(os.environ, {"ARK_API_KEY": "env-key"}, clear=False):
                self.assertEqual("env-key", draftmod.default_api_key(repo))
            with mock.patch.dict(os.environ, {"ARK_API_KEY": ""}, clear=False):
                self.assertEqual("file-key", draftmod.default_api_key(repo))


if __name__ == "__main__":
    unittest.main()