"""Tests for bin/surface-compare.py, run against two stub HTTP servers on 127.0.0.1.

Standard library only: python3 -m unittest bin/tests/test_surface_compare.py
"""

import base64
import gzip
import json
import os
import socket
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

SCRIPT = Path(__file__).resolve().parent.parent / 'surface-compare.py'
USER = 'surface-admin-user'
PASSWORD = 'p@ss w"rd\\&$secret'

INVENTORY = {
    'filters': [{'name': 'EveryFilter', 'patterns': ['/*']}],
    'servlets': [
        {'name': 'PageServlet', 'patterns': ['/api/pages/*', '/api/pages']},
        {'name': 'FeedServlet', 'patterns': ['*.rss']},
        {'name': 'ExactServlet', 'patterns': ['/sparql']},
        {'name': 'CollabServlet', 'patterns': ['/api/collab/Main/updates']},
    ],
}


def plain(handler, body):
    """The answer both stubs give unless a test changes it."""
    return 200, [('Content-Type', 'text/plain'), ('X-Surface', 'yes')], b'ok ' + handler.path.encode('latin-1')


class Stub:
    def __init__(self, answer=plain):
        seen = self.seen = []

        class Handler(BaseHTTPRequestHandler):
            def serve(self):
                length = int(self.headers.get('Content-Length') or 0)
                body = self.rfile.read(length) if length else b''
                seen.append((self.command, self.path, dict(self.headers), body))
                result = answer(self, body)
                if result is None:  # the answer wrote the response itself
                    return
                status, headers, data = result
                self.send_response(status)
                for name, value in headers:
                    self.send_header(name, value)
                self.send_header('Content-Length', str(len(data)))
                self.end_headers()
                if self.command != 'HEAD':
                    self.wfile.write(data)

            def __getattr__(self, name):
                if name.startswith('do_'):
                    return self.serve
                raise AttributeError(name)

            def log_message(self, *args):
                pass

        self.server = ThreadingHTTPServer(('127.0.0.1', 0), Handler)
        self.server.daemon_threads = True
        self.server.handle_error = lambda *args: None
        self.port = self.server.server_address[1]
        self.url = 'http://127.0.0.1:%d' % self.port
        threading.Thread(target=self.server.serve_forever, args=(0.05,), daemon=True).start()

    def close(self):
        self.server.shutdown()
        self.server.server_close()


def closed_url():
    with socket.socket() as s:
        s.bind(('127.0.0.1', 0))
        return 'http://127.0.0.1:%d' % s.getsockname()[1]


class SurfaceCompareTest(unittest.TestCase):

    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = Path(folder.name)
        self.inventory = self.folder / 'inventory.json'
        self.inventory.write_text(json.dumps(INVENTORY))

    def stub(self, answer=plain):
        stub = Stub(answer)
        self.addCleanup(stub.close)
        return stub

    def run_script(self, *args, credentials=True):
        env = {k: v for k, v in os.environ.items() if not k.startswith('SURFACE_')}
        if credentials:
            env.update(SURFACE_USER=USER, SURFACE_PASSWORD=PASSWORD)
        return subprocess.run([sys.executable, str(SCRIPT), '--inventory', str(self.inventory), *args],
                              env=env, capture_output=True, text=True, timeout=60)

    def assertNoCredentials(self, run):
        output = run.stdout + run.stderr
        token = base64.b64encode(('%s:%s' % (USER, PASSWORD)).encode()).decode()
        for secret in (PASSWORD, json.dumps(PASSWORD)[1:-1], USER, token, 'secret'):
            self.assertNotIn(secret, output)

    def test_equal_sides_exit_0(self):
        a, b = self.stub(), self.stub()
        run = self.run_script(a.url, b.url)
        self.assertEqual(0, run.returncode, run.stdout + run.stderr)
        self.assertRegex(run.stdout, r'\d+ requests, 0 differ, 0 allowed differences')
        self.assertIn('authenticated half: run', run.stdout)

    def test_requests_cover_patterns_methods_and_variants(self):
        a, b = self.stub(), self.stub()
        self.run_script(a.url, b.url)
        seen = [(m, p) for m, p, _, _ in a.seen]
        for path in ('/Main', '/api/pages/Main', '/api/pages', '/Main.rss', '/sparql'):
            self.assertIn(('GET', path), seen)
        for method in ('GET', 'HEAD', 'POST', 'PUT', 'DELETE', 'PATCH', 'OPTIONS', 'TRACE'):
            self.assertIn((method, '/api/pages/Main'), seen)
        self.assertNotIn(('GET', '/api/collab/Main/updates'), seen)
        headers = [h for _, _, h, _ in a.seen]
        for name in ('X-Forwarded-Proto', 'X-Forwarded-For', 'Range', 'Authorization'):
            self.assertTrue(any(name in h for h in headers), name)
        self.assertTrue(any(h.get('Accept-Encoding') == 'gzip' for h in headers))
        logins = [body for m, p, _, body in a.seen if p == '/api/auth/login']
        self.assertTrue(any(PASSWORD.encode() in json.dumps(json.loads(body)['password']).encode()
                            or json.loads(body)['password'] == PASSWORD
                            for body in logins if body.startswith(b'{"')))

    def test_deep_sends_every_method_to_every_servlet_url_and_its_variations(self):
        a, b = self.stub(), self.stub()
        run = self.run_script(a.url, b.url, '--deep')
        self.assertEqual(0, run.returncode, run.stdout + run.stderr)
        seen = [(m, p) for m, p, _, _ in a.seen]
        for method in ('GET', 'HEAD', 'POST', 'PUT', 'DELETE', 'PATCH', 'OPTIONS', 'TRACE'):
            for path in ('/sparql', '/api/pages'):
                self.assertIn((method, path), seen)
        for path in ('/sparql/', '/api/pages/a/b/c', '/api/pages;x=1', '/api/pages/a%20b', '/api/pages/%C3%A4%C3%B6'):
            for method in ('GET', 'POST', 'OPTIONS'):
                self.assertIn((method, path), seen)
        self.assertIn(b'{bad', [body for m, _, _, body in a.seen if m == 'DELETE'])
        self.assertFalse([p for _, p in seen if p.startswith('/api/collab')], 'a long poll was opened')

    def test_missing_header_exits_1_and_is_named(self):
        def without(handler, body):
            status, headers, data = plain(handler, body)
            if handler.path == '/sparql':
                headers = [h for h in headers if h[0] != 'X-Surface']
            return status, headers, data

        run = self.run_script(self.stub().url, self.stub(without).url)
        self.assertEqual(1, run.returncode, run.stdout + run.stderr)
        self.assertIn('GET /sparql [anonymous] ExactServlet', run.stdout)
        self.assertIn('header x-surface', run.stdout)
        self.assertRegex(run.stdout, r'\d+ requests, 2 differ')

    def test_one_side_down_exits_2(self):
        a = self.stub()
        for pair in ((a.url, closed_url()), (closed_url(), a.url)):
            run = self.run_script(*pair)
            self.assertEqual(2, run.returncode, run.stdout + run.stderr)
            self.assertIn('unreachable', run.stderr)
        self.assertEqual([], [p for _, p, _, _ in a.seen if p != '/'])

    def test_credentials_never_appear_in_the_output(self):
        def echo(side):
            def answer(handler, body):
                auth = handler.headers.get('Authorization', '')
                told = auth
                if auth.startswith('Basic '):
                    told += ' ' + base64.b64decode(auth[6:]).decode()
                told += ' ' + body.decode('utf8', 'replace')
                return (200, [('Content-Type', 'application/json'), ('X-Told', told.replace('\n', ' '))],
                        ('%s %s' % (side, told)).encode())
            return answer

        run = self.run_script(self.stub(echo('a')).url, self.stub(echo('b')).url)
        self.assertEqual(1, run.returncode, run.stdout + run.stderr)
        self.assertIn('[authenticated]', run.stdout)
        self.assertNoCredentials(run)

    def test_without_credentials_the_authenticated_half_is_skipped(self):
        a, b = self.stub(), self.stub()
        run = self.run_script(a.url, b.url, credentials=False)
        self.assertEqual(0, run.returncode, run.stdout + run.stderr)
        self.assertIn('authenticated half: skipped (SURFACE_USER and SURFACE_PASSWORD not set)', run.stdout)
        self.assertFalse(any('Authorization' in h for _, _, h, _ in a.seen))

    def test_a_host_that_is_not_local_is_refused(self):
        a = self.stub()
        for url in ('http://wiki.example.com:8080', 'http://docker1:8080', 'http://127.0.0.2:%d' % a.port,
                    'http://localhost:80@wiki.example.com', 'http://someone:hunter2@127.0.0.1:%d' % a.port,
                    'ftp://localhost'):
            for pair in ((url, a.url), (a.url, url)):
                run = self.run_script(*pair)
                self.assertEqual(2, run.returncode, url)
                self.assertIn('refusing', run.stderr)
                self.assertNotIn('hunter2', run.stdout + run.stderr)
        self.assertEqual([], a.seen)

    def test_dates_ids_sessions_etags_ports_and_timings_are_normalised(self):
        def volatile(stamp):
            def answer(handler, body):
                port = handler.server.server_address[1]
                fresh = uuid.uuid4()
                text = json.dumps({'id': str(fresh), 'when': '2026-12-%02dT10:11:12.5Z' % stamp,
                                   'epoch': 1798000000000 + stamp, 'durationMs': stamp * 7,
                                   'self': 'http://127.0.0.1:%d/x' % port})
                data = gzip.compress(text.encode(), mtime=stamp)
                return 200, [('Content-Type', 'application/json'), ('Content-Encoding', 'gzip'),
                             ('ETag', 'W/"%s-%d"' % (fresh.hex, stamp)),
                             ('Last-Modified', 'Wed, %02d Dec 2026 10:11:12 GMT' % stamp),
                             ('Set-Cookie', 'JSESSIONID=%s; Path=/; HttpOnly' % fresh.hex.upper())], data
            return answer

        run = self.run_script(self.stub(volatile(3)).url, self.stub(volatile(14)).url)
        self.assertEqual(0, run.returncode, run.stdout + run.stderr)

    def json_pair(self, one, two):
        def always(text):
            return lambda handler, body: (200, [('Content-Type', 'application/json')], text.encode())

        return self.run_script(self.stub(always(one)).url, self.stub(always(two)).url)

    def test_the_order_of_json_keys_does_not_matter_even_in_embedded_json(self):
        inner = ['{"a": 1, "b": [2, 3]}', '{"b": [2, 3], "a": 1}']
        run = self.json_pair(*('{"x": {"k": 1, "l": 2}, "detail": %s}' % json.dumps(i) for i in inner))
        self.assertEqual(0, run.returncode, run.stdout)

    def test_the_order_and_type_of_json_values_and_the_formatting_do_matter(self):
        for one, two in (('{"a": [1, 2]}', '{"a": [2, 1]}'), ('{"a":1}', '{"a": 1}'),
                         ('{"a": 1, "b": 2}', '{"a": 2, "b": 1}'), ('{"a": true, "b": 1}', '{"b": true, "a": 1}'),
                         ('{"a":"1"}', '{"a": 1 }'), ('{"a":1,"a":2}', '{"a":2,"a":1}')):
            self.assertEqual(1, self.json_pair(one, two).returncode, one)

    def test_generated_page_ids_are_normalised(self):
        run = self.json_pair('{"id": "pl\\u001f01MAHP12HNRBGJSRN58NHCDKYV"}', '{"id": "pl\\u001f01MAHP10JWQ7FEWM4TAWBMY3KP"}')
        self.assertEqual(0, run.returncode, run.stdout)

    def test_the_build_id_is_normalised(self):
        def built(build):
            page = '<meta name="build-version" content="%s" /><script src="/assets/index-%s.js">' % (build, build[:8])
            return lambda handler, body: (200, [('Content-Type', 'text/html'), ('X-Build-Version', build)], page.encode())

        run = self.run_script(self.stub(built('f2fcbae3f5a7f284')).url, self.stub(built('efc0b1bdb1a4fdb0')).url)
        self.assertEqual(0, run.returncode, run.stdout)
        run = self.run_script(self.stub(built('f2fcbae3f5a7f284')).url, self.stub(built('unknown-build')).url)
        self.assertEqual(1, run.returncode, run.stdout)

    def test_metrics_ignore_collector_causes_but_not_a_missing_series(self):
        def metrics(cause, *more):
            lines = ['# HELP jvm_gc_pause_seconds x', 'jvm_gc_pause_seconds_count{cause="%s"} 1' % cause, *more]
            return '\n'.join(lines) + '\n'

        run = self.json_pair(metrics('G1 Evacuation'), metrics('Metadata full'))
        self.assertEqual(0, run.returncode, run.stdout)
        run = self.json_pair(metrics('x', 'wikantik_pages 3'), metrics('x'))
        self.assertEqual(1, run.returncode, run.stdout)

    def test_a_cleared_cookie_and_a_set_cookie_still_differ(self):
        def cookie(value):
            def answer(handler, body):
                return 200, [('Set-Cookie', 'token=%s; Path=/' % value)], b''
            return answer

        run = self.run_script(self.stub(cookie('abc123')).url, self.stub(cookie('')).url)
        self.assertEqual(1, run.returncode, run.stdout)
        self.assertIn('header set-cookie', run.stdout)

    def test_allowed_differences_are_counted(self):
        def changed(handler, body):
            status, headers, data = plain(handler, body)
            return status, headers + ([('X-New', '1')] if handler.path == '/sparql' else []), data

        allow = self.folder / 'allow.txt'
        allow.write_text('# expected\n\n^GET /sparql .*header x-new:\n')
        run = self.run_script(self.stub().url, self.stub(changed).url, '--allow', str(allow))
        self.assertEqual(0, run.returncode, run.stdout + run.stderr)
        self.assertRegex(run.stdout, r'0 differ, 2 allowed differences')

    def test_a_rate_limited_request_is_sent_again(self):
        refused = set()

        def limited(handler, body):
            if handler.path == '/sparql' and not refused:
                refused.add(handler.path)
                return 429, [('Content-Type', 'application/json'), ('Retry-After', '1')], b'{"retryAfterMs":50}'
            return plain(handler, body)

        run = self.run_script(self.stub().url, self.stub(limited).url)
        self.assertTrue(refused)
        self.assertEqual(0, run.returncode, run.stdout + run.stderr)

    def test_an_endless_answer_is_cut_off_at_the_timeout(self):
        def drip(handler, body):
            if handler.path != '/sparql' or handler.headers.get('Authorization'):
                return plain(handler, body)
            handler.send_response(200)
            handler.end_headers()
            end = time.monotonic() + 3
            while time.monotonic() < end:
                handler.wfile.write(b'.')
                handler.wfile.flush()
                time.sleep(0.05)
            return None

        started = time.monotonic()
        run = self.run_script(self.stub(drip).url, self.stub(drip).url, '--timeout', '0.5')
        self.assertLess(time.monotonic() - started, 6)
        self.assertEqual(1, run.returncode, run.stdout + run.stderr)
        self.assertIn('timed out on both sides', run.stdout)

    def test_help_prints_the_header(self):
        run = subprocess.run([sys.executable, str(SCRIPT), '--help'], capture_output=True, text=True, timeout=30)
        self.assertEqual(0, run.returncode)
        for word in ('Usage:', 'Exit codes:', 'SURFACE_PASSWORD', 'localhost'):
            self.assertIn(word, run.stdout)


if __name__ == '__main__':
    unittest.main()
