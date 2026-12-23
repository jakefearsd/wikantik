#!/usr/bin/env python3
#
# bin/surface-compare.py - send the same requests to two test copies of the wiki and print every
# answer that differs (status, headers, body), to show that a change of container is invisible.
#
# Usage:
#   bin/surface-compare.py BASE_A BASE_B [--deep] [--allow FILE] [--inventory FILE] [--timeout SECONDS]
#   bin/surface-compare.py --help
#
#   BASE_A, BASE_B    e.g. http://localhost:8080 http://localhost:8081 (old, new)
#   --deep            also every method on every servlet URL, and every such URL with a sub-path, a
#                     trailing slash, a ";" parameter and encoded characters (several thousand
#                     requests; start the copies with the rate limits off or it takes minutes)
#   --allow FILE      one regular expression per line (# starts a comment) for expected
#                     differences. Each is searched in "METHOD path [variant] Servlet detail"; a
#                     matching difference is counted in the summary but not printed.
#   --inventory FILE  surface inventory; default
#                     wikantik-war/src/main/surface/container-surface.json
#   --timeout SECONDS per request (default 15)
#
# Environment: SURFACE_USER and SURFACE_PASSWORD are an administrator of BOTH copies. Without
# both, the authenticated half is skipped and the summary says so. They are never printed.
#
# Acts on: the two copies given, and nothing else. FOR TEST COPIES ONLY: some requests write
# (login, PUT, DELETE, PATCH), so any base URL whose host is not localhost, 127.0.0.1 or ::1 is
# refused before a request is sent. Redirects are not followed. Endpoints that stream without
# ending are not requested (STREAMING in this file).
#
# Requests: every inventory pattern (one sample path each, anonymous and with basic auth), a fixed
# list of pages, feeds, APIs and malformed URLs, all methods on six paths, both forwarded headers,
# range, gzip, good and bad logins. Dates, ids, session ids, ETags, ports and timings are
# normalised before comparing, and the order of keys in a JSON object does not count.
#
# Exit codes:
#   0   no difference (apart from allowed ones)
#   1   at least one difference
#   2   could not compare (bad arguments, a host that is not local, a side unreachable,
#       unreadable inventory or allow file)

import argparse
import base64
import gzip
import hashlib
import html
import http.client
import json
import os
import re
import sys
import time
import urllib.parse
import zlib
from pathlib import Path

LOCAL_HOSTS = ('localhost', '127.0.0.1', '::1')
DEFAULT_INVENTORY = Path(__file__).resolve().parent.parent / 'wikantik-war/src/main/surface/container-surface.json'

# (name, method, path expression, text the Accept header must hold for the exclusion to apply)
STREAMING = (
    ('collaboration long-poll', 'GET', r'^/api/collab/[^/]+/updates', ''),
    ('MCP server-sent events', 'GET', r'^/(knowledge-mcp|wikantik-admin-mcp)', 'text/event-stream'),
)

PATHS = '''/ /index.html /wiki/Main /wiki/Main?format=md /wiki/Main?format=json /wiki/NoSuchPage /edit/Main
/diff/Main /search /graph /page-graph /login /preferences /me/mentions /reset-password /admin /admin/
/admin/users /admin/audit /api/pages/Main /api/pages/NoSuch /api/pages /api/search?q=wiki /api/search
/api/health /api/health/ready /api/health/drain /api/capabilities /api/auth/user /api/auth/logout
/api/nosuch /nosuch /nosuch.js /robots.txt /ads.txt /favicon.svg /build-version.txt /sitemap.xml
/news-sitemap.xml /feed.xml /atom.xml /error/Forbidden.html /WEB-INF/web.xml /META-INF/MANIFEST.MF
/assets /assets/ /images /images/ /favicons /export/Main /id/abc /sparql /knowledge-mcp
/wikantik-admin-mcp /tools/openapi.json /tools/search /scim/v2/Users /attach/Main/x.png
/api/attachments/Main /sso/login /sso/callback /sso/backchannel /api/spring /wiki/ /wiki
/wiki/Main;jsessionid=1 /wiki/%2e%2e/x /wiki/a%2Fb /wiki/a%5Cb /wiki/%zz /wiki/%00 /wiki/<x>
/wiki/Main?a=[1] /api/pages/Caf%C3%A9 /api/bundle?q=wiki'''.split()

METHOD_PATHS = ('/', '/wiki/Main', '/api/pages/Main', '/robots.txt', '/nosuch', '/admin/users')
METHODS = ('GET', 'HEAD', 'POST', 'PUT', 'DELETE', 'PATCH', 'OPTIONS', 'TRACE')
STATIC_PATHS = ('/robots.txt', '/favicon.svg', '/index.html', '/wiki/Main', '/api/pages/Main')
INTERNAL_PATHS = ('/api/health', '/metrics')
# What --deep appends to a URL. The page does not exist, so a write finds nothing to change.
MISSING = 'SurfaceCompareNoSuchPage'
DEEP_SUFFIXES = ('/', '/' + MISSING, '/' + MISSING + '/', '/a/b/c', ';x=1', '/' + MISSING + ';x=1', '/a%20b', '/%C3%A4%C3%B6',
                 '/a+b', '/a%3Bb', '//' + MISSING, '/.', '?q=%C3%A4&q=2')
# Would take a copy out of service, or end the comparison's own sign-in.
DEEP_EXCLUDED = re.compile(r'^/(admin/ha|api/health/drain|api/collab|analytics)(/|$|;|\?)')
FORWARDED = (('forwarded-proto', {'X-Forwarded-Proto': 'https'}),
             ('forwarded-for', {'X-Forwarded-For': '203.0.113.9'}))
VARIANTS = (('gzip', {'Accept-Encoding': 'gzip'}), ('range', {'Range': 'bytes=0-9'}),
            ('html', {'Accept': 'text/html'})) + FORWARDED

RATE_LIMIT_RETRIES = 5

SKIPPED_HEADERS = {'date', 'x-request-id', 'x-correlation-id', 'traceparent', 'keep-alive'}

NORMALISE = tuple((re.compile(pattern), replacement) for pattern, replacement in (
    (r'(?:Mon|Tue|Wed|Thu|Fri|Sat|Sun), \d\d[ -]\w{3}[ -]\d{4} \d\d:\d\d:\d\d GMT', '<date>'),
    (r'\d{4}-\d\d-\d\d[T ]\d\d:\d\d(?::\d\d(?:\.\d+)?)?(?:Z|[+-]\d\d:?\d\d)?', '<date>'),
    (r'(?i)(jsessionid=)[\w.#-]+', r'\1*'),
    (r'[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}', '<id>'),
    (r'(?<![0-9A-Z])0[0-7][0-9A-HJKMNP-TV-Z]{24}(?![0-9A-Z])', '<page id>'),
    (r'(/assets/[\w.-]+?-)[\w-]{8}(\.\w+)', r'\1<hash>\2'),
    (r'(name="build-version" content=")[0-9a-f]{16}"', r'\1<build>"'),
    (r'(?<![0-9a-fA-F])[0-9a-fA-F]{32,}(?![0-9a-fA-F])', '<hex>'),
    (r'(?<![\d.])\d{10,13}(?!\d)', '<number>'),
    (r'("\w*(?:Ms|Millis|_ms|[Uu]ptime|[Dd]uration|[Ll]atency|[Ee]lapsed)"\s*:\s*)\d+(?:\.\d+)?', r'\1<time>'),
    (r'(;\s*dur=)[\d.]+', r'\1<time>'),
))


class Unusable(Exception):
    """The comparison cannot be made; exit 2."""


class Side:
    def __init__(self, name, url):
        try:
            parts = urllib.parse.urlsplit(url)
            host, port = parts.hostname, parts.port
        except ValueError:
            raise Unusable('refusing %s: not a valid URL' % name) from None
        # The URL is never echoed: it may hold a password.
        if parts.scheme not in ('http', 'https'):
            raise Unusable('refusing %s: not an http or https URL' % name)
        if parts.username is not None or parts.password is not None:
            raise Unusable('refusing %s: no user or password in a URL; use SURFACE_USER and SURFACE_PASSWORD' % name)
        if host not in LOCAL_HOSTS:
            raise Unusable('refusing %s: host %r is not localhost, 127.0.0.1 or ::1. Some requests write, so this '
                           'script runs against local test copies only' % (name, host))
        self.name, self.host = name, host
        self.connection = http.client.HTTPSConnection if parts.scheme == 'https' else http.client.HTTPConnection
        self.port = port or self.connection.default_port
        self.prefix = parts.path.rstrip('/')

    def send(self, method, path, headers, body, timeout):
        """The answer to one request; a rate-limited one (429) is sent again after the wait it asks for."""
        for _ in range(RATE_LIMIT_RETRIES):
            result = self.send_once(method, path, headers, body, timeout)
            if result[0] != 429:
                return result
            asked = re.search(rb'"retryAfterMs"\s*:\s*(\d{1,6})', result[2])
            time.sleep(min(int(asked[1]) / 1000 if asked else 1, 2) + 0.02)
        return self.send_once(method, path, headers, body, timeout)

    def send_once(self, method, path, headers, body, timeout):
        """(status, [(header, value)], bytes); status is a text when there was no complete answer."""
        connection = self.connection(self.host, self.port, timeout=timeout)
        connection._validate_path = lambda url: None  # malformed URLs are part of the comparison
        deadline = time.monotonic() + timeout
        try:
            # A fixed Host keeps absolute links equal although the two copies listen on different ports.
            connection.request(method, self.prefix + path, body=body, headers={'Host': 'wiki.test', **headers})
            response = connection.getresponse()
            chunks = []
            while True:
                chunk = response.read1(65536)
                if not chunk:
                    break
                chunks.append(chunk)
                if time.monotonic() > deadline:
                    return 'timeout', [], b''
            return response.status, response.getheaders(), b''.join(chunks)
        except TimeoutError:
            return 'timeout', [], b''
        except ConnectionRefusedError:
            raise Unusable('%s is unreachable: connection refused on port %d' % (self.name, self.port)) from None
        except (OSError, http.client.HTTPException) as error:
            return 'no answer (%s)' % type(error).__name__, [], b''
        finally:
            connection.close()

    def check(self, timeout):
        status = self.send('GET', '/', {}, None, timeout)[0]
        if not isinstance(status, int):
            raise Unusable('%s is unreachable: %s on port %d' % (self.name, status, self.port))


def secrets_of(user, password):
    """Every form in which an answer could echo the credentials, longest first."""
    if not user or not password:
        return []
    found = {base64.b64encode(('%s:%s' % (user, password)).encode()).decode()}
    for value in (user, password):
        escaped = json.dumps(value)[1:-1]
        found.update((value, escaped, json.dumps(escaped)[1:-1], json.dumps(value, ensure_ascii=False)[1:-1],
                      urllib.parse.quote(value, safe=''), urllib.parse.quote_plus(value), html.escape(value),
                      value.encode().decode('latin-1')))
    return sorted(found, key=len, reverse=True)


def normalise(text, side, secrets):
    for secret in secrets:
        text = text.replace(secret, '<credential>')
    text = re.sub(r'(?<!\d)%d(?!\d)' % side.port, 'PORT', text)
    for pattern, replacement in NORMALISE:
        text = pattern.sub(replacement, text)
    return text


def answer(side, secrets, status, header_list, data):
    """The comparable form of one answer: (status, {header: [values]}, body, body was rewritten)."""
    headers = {}
    for name, value in header_list:
        name = name.lower()
        if name in SKIPPED_HEADERS:
            continue
        if name == 'etag':
            value = re.sub(r'"[^"]*"', '"#"', value)
        elif name == 'x-build-version':
            value = re.sub(r'^[0-9a-f]{16}$', '<build>', value)
        elif name == 'set-cookie':
            value = re.sub(r'^([^=;]+=)[^;"]+', r'\1*', value)  # an emptied cookie stays visibly empty
        headers.setdefault(name, []).append(normalise(value, side, secrets))
    raw = data
    if data and 'gzip' in headers.get('content-encoding', []):
        try:
            data = gzip.decompress(data)
        except (OSError, EOFError, zlib.error) as error:
            print('warning: %s sent an unreadable gzip body (%s)' % (side.name, type(error).__name__), file=sys.stderr)
    try:
        body = data.decode('utf-8')
    except UnicodeDecodeError:
        return status, headers, 'binary sha256 ' + hashlib.sha256(data).hexdigest(), data != raw
    body = normalise(body, side, secrets)
    if body.startswith('# HELP '):  # metrics: the series must match, their values cannot; one series per
        # reason the garbage collector happened to run says nothing about the application
        body = '\n'.join(sorted(re.sub(r'^([^#].*) \S+$', r'\1 #', line) for line in body.splitlines()
                                if not line.startswith('jvm_gc_pause_seconds')))
    return status, {name: sorted(values) for name, values in headers.items()}, body, body.encode() != raw


def unordered(text):
    """JSON text with its objects' keys in one order, also inside strings holding JSON; None if it is not JSON."""
    def pairs(found):
        return {'pairs': [[key, inner(value)] for key, value in sorted(found, key=lambda pair: pair[0])]}

    def inner(value):
        return unordered(value) or value if isinstance(value, str) and value[:1] in ('{', '[') else value

    try:
        return json.dumps(json.loads(text, object_pairs_hook=pairs))
    except (ValueError, TypeError, RecursionError):
        return None


def same_body(a, b):
    """Equal, or JSON that differs only in the order of keys: a hash map's order varies from start to start."""
    if a == b:
        return True
    return len(a) == len(b) and a[:1] in ('{', '[') and unordered(a) is not None and unordered(a) == unordered(b)


def differences(a, b):
    if a[0] == b[0] == 'timeout':
        return ['timed out on both sides']
    found = []
    if a[0] != b[0]:
        found.append('status: %s -> %s' % (a[0], b[0]))
    for name in sorted(set(a[1]) | set(b[1])):
        # A length follows the body: it says nothing new once dates or ids were rewritten or the
        # body already differs, and a compressed length varies with them (HEAD has no body to tell).
        if name == 'content-length' and (a[3] or b[3] or a[2] != b[2] or 'content-encoding' in a[1]):
            continue
        if a[1].get(name) != b[1].get(name):
            found.append('header %s: %s -> %s' % (name, shown(a[1].get(name)), shown(b[1].get(name))))
    if not same_body(a[2], b[2]):
        at = next((i for i, (x, y) in enumerate(zip(a[2], b[2])) if x != y), min(len(a[2]), len(b[2])))
        window = slice(max(0, at - 30), at + 60)
        found.append('body at %d (lengths %d, %d): %r -> %r'
                     % (at, len(a[2]), len(b[2]), a[2][window], b[2][window]))
    return found


def shown(values):
    return '(absent)' if values is None else str(values)[:200]


def sample(pattern):
    if pattern.startswith('*.'):
        return '/Main' + pattern[1:]
    if pattern.endswith('/*'):
        return pattern[:-1] + 'Main'
    return pattern or '/'


def read_inventory(path):
    """[(sample path, servlet name or '')] for every pattern of every filter and servlet."""
    try:
        data = json.loads(Path(path).read_text(encoding='utf-8'))
        found = [(sample(pattern), '') for entry in data.get('filters', []) for pattern in entry.get('patterns', [])]
        found += [(sample(pattern), entry['name'])
                  for entry in data['servlets'] for pattern in entry.get('patterns', [])]
    except (OSError, ValueError, KeyError, TypeError, AttributeError) as error:
        raise Unusable('cannot read the inventory %s (%s)' % (path, type(error).__name__)) from None
    return found


def deep_requests(inventory, who):
    """Every method on every servlet URL, and GET, POST and OPTIONS on its variations."""
    bases = dict.fromkeys(re.sub(r'/Main$', '', path) for path, name in inventory if name)
    bases = [base for base in bases if base and not DEEP_EXCLUDED.match(base)]
    found = [(method, base, variant, headers, None) for base in bases for method in METHODS for variant, headers in who]
    found += [(method, base + suffix, variant, headers, None) for base in bases for suffix in DEEP_SUFFIXES
              for method in ('GET', 'POST', 'OPTIONS') for variant, headers in who]
    as_json = {'Content-Type': 'application/json', 'Origin': 'https://elsewhere.test'}
    return found + [(method, base + '/' + MISSING, variant + ', ' + kind, {**headers, **as_json}, body) for base in bases
                    for method in ('POST', 'PUT', 'PATCH', 'DELETE') for variant, headers in who
                    for kind, body in (('empty object', b'{}'), ('broken JSON', b'{bad'))]


def build_requests(inventory, user, password, deep=False):
    """[(method, path, variant, headers, body)] without repeats, and the servlet names per path."""
    names = {}
    for path, name in inventory:
        if name and name not in names.setdefault(path, []):
            names[path].append(name)
    paths = list(dict.fromkeys([path for path, _ in inventory] + PATHS))
    who = [('anonymous', {})]
    if user and password:
        basic = base64.b64encode(('%s:%s' % (user, password)).encode()).decode()
        who.append(('authenticated', {'Authorization': 'Basic ' + basic}))

    requests = [('GET', path, variant, headers, None) for path in paths for variant, headers in who]
    requests += [(method, path, 'anonymous', {}, None) for method in METHODS if method != 'GET'
                 for path in METHOD_PATHS]
    requests += [('GET', path, variant, headers, None) for path in STATIC_PATHS for variant, headers in VARIANTS]
    requests += [('GET', path, variant, headers, None) for path in INTERNAL_PATHS for variant, headers in FORWARDED]
    requests += [('GET', path, 'anonymous, html', {'Accept': 'text/html'}, None)
                 for path in ('/nosuch', '/admin/users')]

    as_json = {'Content-Type': 'application/json'}
    as_form = {'Content-Type': 'application/x-www-form-urlencoded'}
    logins = [('unknown user', json.dumps({'username': 'surface-compare-nobody', 'password': 'wrong'})),
              ('broken JSON', '{bad'), ('empty body', '')]
    if user and password:
        logins.insert(0, ('good login', json.dumps({'username': user, 'password': password})))
    requests += [('POST', '/api/auth/login', variant, as_json, body.encode()) for variant, body in logins]
    requests += [('POST', '/sso/backchannel', 'form', as_form, b'logout_token=x'),
                 ('PATCH', '/api/pages/Main', 'json', as_json, b'{}'),
                 ('PUT', '/api/pages/Main', 'form', as_form, b'a=b')]
    if deep:
        requests += deep_requests(inventory, who)
    return requests, names


def excluded(method, path, headers):
    return any(method == verb and re.search(expression, path) and accept in headers.get('Accept', '')
               for _, verb, expression, accept in STREAMING)


def read_allowed(path):
    if path is None:
        return []
    try:
        lines = Path(path).read_text(encoding='utf-8').splitlines()
        return [re.compile(line.strip()) for line in lines if line.strip() and not line.strip().startswith('#')]
    except (OSError, UnicodeDecodeError, re.error) as error:
        raise Unusable('cannot use the allow file %s: %s' % (path, error)) from None


def compare(args):
    sides = (Side('BASE_A', args.base_a), Side('BASE_B', args.base_b))
    allowed = read_allowed(args.allow)
    user, password = os.environ.get('SURFACE_USER'), os.environ.get('SURFACE_PASSWORD')
    requests, names = build_requests(read_inventory(args.inventory), user, password, args.deep)
    secrets = secrets_of(user, password)
    for side in sides:
        side.check(args.timeout)

    sent = differing = expected = skipped = 0
    for method, path, variant, headers, body in requests:
        if excluded(method, path, headers):
            skipped += 1
            continue
        sent += 1
        a, b = (answer(side, secrets, *side.send(method, path, headers, body, args.timeout)) for side in sides)
        label = ' '.join([method, path, '[%s]' % variant] + names.get(path, []))
        unexpected = []
        for detail in differences(a, b):
            if any(rule.search('%s %s' % (label, detail)) for rule in allowed):
                expected += 1
            else:
                unexpected.append(detail)
        if unexpected:
            differing += 1
            print(label + ''.join('\n    ' + detail for detail in unexpected), flush=True)

    half = 'run' if user and password else 'skipped (SURFACE_USER and SURFACE_PASSWORD not set)'
    print('%d requests, %d differ, %d allowed differences, %d streaming skipped, authenticated half: %s'
          % (sent, differing, expected, skipped, half))
    return 1 if differing else 0


def print_help():
    with open(__file__, encoding='utf-8') as source:
        for line in source:
            if line.startswith('#!'):
                continue
            if not line.startswith('#'):
                break
            print(re.sub(r'^# ?', '', line.rstrip('\n')))


def main(argv):
    if '-h' in argv or '--help' in argv:
        print_help()
        return 0
    parser = argparse.ArgumentParser(prog='surface-compare.py', add_help=False, allow_abbrev=False,
                                     usage='%(prog)s BASE_A BASE_B [--deep] [--allow FILE] (--help for more)')
    parser.add_argument('base_a', metavar='BASE_A')
    parser.add_argument('base_b', metavar='BASE_B')
    parser.add_argument('--deep', action='store_true')
    parser.add_argument('--allow', metavar='FILE')
    parser.add_argument('--inventory', metavar='FILE', default=DEFAULT_INVENTORY)
    parser.add_argument('--timeout', metavar='SECONDS', type=float, default=15.0)
    args = parser.parse_args(argv)
    try:
        return compare(args)
    except Unusable as error:
        print('surface-compare: %s' % error, file=sys.stderr)
        return 2


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
