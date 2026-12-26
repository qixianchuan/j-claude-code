"""离线验收本地发行包：python scripts/smoke-release.py dist/jcc-<版本>。"""
import argparse
import hashlib
import json
import os
import queue
import re
import secrets
import subprocess
import tempfile
import threading
from http.client import HTTPConnection
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from xml.etree import ElementTree


ROOT = Path(__file__).resolve().parents[1]
TIMEOUT = 20


def check(condition, message):
    if not condition:
        raise RuntimeError(message)


class Model(BaseHTTPRequestHandler):
    """只响应本次测试的流式对话，保存请求以验证跨进程恢复。"""

    def log_message(self, *_):
        pass

    def do_POST(self):
        if self.path != '/v1/chat/completions':
            self.send_error(404)
            return
        payload = json.loads(self.rfile.read(int(self.headers['Content-Length'])))
        self.server.requests.append(payload['messages'])
        text = f'reply-{len(self.server.requests)}'
        frames = [{'delta': {'content': text}, 'finish_reason': None},
                  {'delta': {}, 'finish_reason': 'stop'}]
        self.send_response(200)
        self.send_header('Content-Type', 'text/event-stream')
        self.end_headers()
        for frame in frames:
            data = json.dumps({'choices': [dict(frame, index=0)]})
            self.wfile.write(f'data: {data}\n\n'.encode())
        self.wfile.write(b'data: [DONE]\n\n')


def request(port, path, status, token=None):
    conn = HTTPConnection('127.0.0.1', port, timeout=TIMEOUT)
    try:
        headers = {'Content-Type': 'application/json'}
        if token:
            headers['Authorization'] = 'Bearer ' + token
        if path == '/health':
            conn.request('GET', path)
        else:
            conn.request('POST', path, json.dumps({'prompt': 'http-turn'}), headers)
        response = conn.getresponse()
        check(response.status == status, f'{path}: HTTP {response.status}, expected {status}')
        body = response.read().decode()
        if path == '/run' and status == 200:
            check(response.headers.get_content_type() == 'text/event-stream', '响应不是 SSE')
            return [json.loads(line[5:]) for line in body.splitlines() if line.startswith('data:')]
    finally:
        conn.close()


def verify_service(command, cwd, env, requests):
    token = secrets.token_hex(16)
    ports = queue.Queue()
    with subprocess.Popen([*command, '--serve'], cwd=cwd, env=dict(env, JCC_HTTP_TOKEN=token),
                          stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE) as proc:
        def read_port():
            for line in proc.stderr:
                match = re.search(rb'http://127\.0\.0\.1:(\d+) ', line)
                if match:
                    ports.put(int(match[1]))
            ports.put(None)

        reader = threading.Thread(target=read_port, daemon=True)
        reader.start()
        try:
            port = ports.get(timeout=TIMEOUT)
            check(port, '服务未报告本地监听端口')
            request(port, '/health', 200)
            before = len(requests)
            request(port, '/run', 401)
            check(len(requests) == before, '未授权请求触发了模型调用')
            events = request(port, '/run', 200, token)
            check([e['type'] for e in events] == ['delta', 'result'], 'SSE 事件顺序错误')
            check(events[0]['text'] == events[1]['text'] == f'reply-{before + 1}'
                  and events[1]['is_error'] is False, 'SSE 终态错误')
        finally:
            if proc.poll() is None:
                proc.terminate()
                try:
                    proc.wait(timeout=TIMEOUT)
                except subprocess.TimeoutExpired:
                    proc.kill()
                    proc.wait()
            reader.join(timeout=TIMEOUT)


def verify_jar(jar, version, root, model):
    home = root / 'home'
    cwd = root / 'sample project'
    home.mkdir()
    cwd.mkdir()
    java = Path(os.environ['JAVA_HOME']) / 'bin' / 'java' if os.getenv('JAVA_HOME') else 'java'
    command = [str(java), f'-Duser.home={home}', f'-Djcc.home={home}', '-jar', str(jar)]
    env = {k: os.environ[k] for k in ('PATH', 'SystemRoot', 'TEMP', 'TMP', 'LANG') if k in os.environ}
    env.update(JCC_HOME=str(home), JCC_PROVIDER='openai', OPENAI_MODEL='offline',
               OPENAI_API_KEY='local-test-only', OPENAI_BASE_URL=f'http://127.0.0.1:{model.server_port}/v1')

    def run(*args, code=0):
        result = subprocess.run([*command, *args], env=env, cwd=cwd, stdin=subprocess.DEVNULL,
                                capture_output=True, timeout=TIMEOUT)
        check(result.returncode == code, f'{args}: exit {result.returncode}, expected {code}: '
              + result.stderr.decode(errors='replace')[-400:])
        return result.stdout.decode(errors='replace').strip()

    check(run('--version') == 'jcc ' + version, '版本与 pom 不一致')
    check('--serve' in run('--help'), '缺少服务帮助')
    run('--invalid-option', code=2)
    run('--serve', code=2)
    check(not any((home / '.jcc' / 'projects').glob('*/*.jsonl')), '缺少令牌却创建了会话')
    run('--continue', '-p', 'invalid', code=2)
    check(not model.requests, '错误参数不应调用模型')
    print('PASS: version, help, exit codes')
    first = json.loads(run('-p', 'first-turn', '--output-format', 'json'))
    check(first['text'] == 'reply-1', '首轮 JSON 错误')
    files = list((home / '.jcc' / 'projects').glob('*/*.jsonl'))
    check(len(files) == 1, '未找到唯一隔离会话')
    stream = run('--resume', files[0].stem, '-p', 'second-turn', '--output-format', 'stream-json')
    events = [json.loads(line) for line in stream.splitlines()]
    check(events[-1]['type'] == 'result' and events[-1]['result'] == 'reply-2', '恢复终态错误')
    history = [(m['role'], m['content']) for m in model.requests[1] if m['role'] != 'system']
    check(history == [('user', 'first-turn'), ('assistant', 'reply-1'), ('user', 'second-turn')],
          '恢复消息或顺序错误')
    check('reply-2' in files[0].read_text(encoding='utf-8'), '恢复结果未写回原会话')
    check(run('-p', 'plain-turn', '--output-format', 'text') == 'reply-3', '纯文本输出错误')
    print('PASS: json, stream-json, resume history, text')
    verify_service(command, cwd, env, model.requests)
    check(len(model.requests) == 4, '模型调用次数错误')
    print('PASS: health, unauthorized, authenticated SSE')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('dist', type=Path)
    dist = parser.parse_args().dist.resolve()
    version = ElementTree.parse(ROOT / 'pom.xml').findtext('{*}version')
    jar = dist / 'jcc.jar'
    entries = [line.split()[0] for line in (dist / 'sha256sums.txt').read_text().splitlines()
               if re.fullmatch(r'[0-9a-f]{64}\s+\*?jcc\.jar', line)]
    check(entries == [hashlib.sha256(jar.read_bytes()).hexdigest()], '发行包 JAR 校验和不匹配')
    print('PASS: sha256')
    with tempfile.TemporaryDirectory() as tmp, ThreadingHTTPServer(('127.0.0.1', 0), Model) as model:
        model.requests = []
        thread = threading.Thread(target=model.serve_forever, daemon=True)
        thread.start()
        try:
            verify_jar(jar, version, Path(tmp), model)
        finally:
            model.shutdown()
            thread.join()


if __name__ == '__main__':
    main()
