#!/usr/bin/env bash
# Tests wikantik-it-tests/bin/it-app.sh with a stub java that serves /api/health. Starts no wiki.
# Usage: bin/tests/test-it-app.sh   Exit 0 when every check passes. Takes about 10 seconds.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
APP="${ROOT}/wikantik-it-tests/bin/it-app.sh"
fail() { echo "FAIL: $*" >&2; exit 1; }
ok()   { echo "ok: $*"; }

TMP="$(mktemp -d)"
RUN="${TMP}/target/app"
# "|| true": the process is usually gone by then, and under set -e a failing kill would end the trap, and the test, with 1.
cleanup() { [[ ! -f "${RUN}/pid" ]] || kill -9 "$(cat "${RUN}/pid")" 2>/dev/null || true; rm -rf "${TMP}"; }
trap cleanup EXIT
mkdir -p "${TMP}/jdk/bin" "${TMP}/war/WEB-INF/lib"
cat > "${TMP}/jdk/bin/java" <<'S'
#!/usr/bin/env bash
printf '%s\n' "$@" > "${ARGS_FILE}"
env | grep '^POSTGRES_' | sort > "${ARGS_FILE}.env"
[[ "${STUB:-}" != dies ]] || { echo "the reason it died"; exit 1; }
exec python3 - "$@" <<'P'
import http.server, os, signal, sys
opts = dict(a[2:].split('=', 1) for a in sys.argv[1:] if a.startswith('-D') and '=' in a)
if os.environ.get('STUB') == 'stubborn':
    signal.signal(signal.SIGTERM, signal.SIG_IGN)
class H(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        self.send_response(200 if self.path == opts['server.servlet.context-path'] + '/api/health' else 404)
        self.end_headers()
    def log_message(self, *a): pass
http.server.HTTPServer(('127.0.0.1', int(opts['server.port'])), H).serve_forever()
P
S
chmod +x "${TMP}/jdk/bin/java"
PORT="$(python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1",0)); print(s.getsockname()[1])')"
# shellcheck disable=SC2016  # a dollar sign in a password must arrive as it is
export JAVA_HOME="${TMP}/jdk" ARGS_FILE="${TMP}/args" IT_APP_WEBAPP="${TMP}/war" IT_APP_PORT="${PORT}" \
    IT_APP_CONTEXT=/some-it IT_APP_JAVA_OPTS='-Dextra="a b"' IT_APP_START_SECONDS=10 IT_APP_STOP_SECONDS=2 \
    POSTGRES_HOST=localhost POSTGRES_PORT=1 POSTGRES_PASSWORD='p$x'
alive() { kill -0 "$1" 2>/dev/null; }
gone()  { for _ in $(seq 60); do alive "$1" || return 0; sleep 0.1; done; return 1; }

# Piped, as Maven's exec plugin runs it: start must return although the application goes on running.
timeout 20 "${APP}" start "${RUN}" 2>&1 | cat > "${TMP}/out" || fail "start: $(cat "${TMP}/out")"
PID="$(cat "${RUN}/pid")"
alive "${PID}" || fail "not running after start"
grep -qxF -- '-Dextra=a b' "${ARGS_FILE}" || fail "java options lost"
grep -qxF -- "-Dwikantik.it.run=${RUN}" "${ARGS_FILE}" || fail "no marker for clean_zombies"
# shellcheck disable=SC2016
grep -qxF 'POSTGRES_PASSWORD=p$x' "${ARGS_FILE}.env" || fail "database settings lost"
ok "start returns once /api/health answers"

"${APP}" stop "${RUN}" >/dev/null
alive "${PID}" && fail "still running after stop"
"${APP}" stop "${RUN}" >/dev/null || fail "a second stop must be harmless"
ok "stop, and stop again"

STUB=stubborn "${APP}" start "${RUN}" >/dev/null
PID="$(cat "${RUN}/pid")"
"${APP}" stop "${RUN}" > "${TMP}/out"
alive "${PID}" && fail "a process that ignores SIGTERM survived"
grep -q SIGKILL "${TMP}/out" || fail "the SIGKILL was not reported"
ok "SIGKILL after the limit"

rc=0; T0=${SECONDS}; STUB=dies "${APP}" start "${RUN}" > "${TMP}/out" 2>&1 || rc=$?
[[ ${rc} == 1 && $((SECONDS - T0)) -lt 5 ]] || fail "dead application: exit ${rc} after $((SECONDS - T0)) s"
grep -q 'the reason it died' "${TMP}/out" || fail "the end of the log was not shown"
ok "an application that dies fails the start at once and shows its log"

sleep 60 & OTHER=$!
echo "${OTHER}" > "${RUN}/pid"
"${APP}" stop "${RUN}" >/dev/null
alive "${OTHER}" || fail "stop killed a process that is not the application"
kill "${OTHER}"
ok "a reused process id is left alone"

# Maven dies between start and stop.
bash -c '"$1" start "$2" >/dev/null; sleep 60' maven "${APP}" "${RUN}" & MAVEN=$!
for _ in $(seq 100); do [[ -f "${RUN}/pid" ]] && curl -s -o /dev/null "http://127.0.0.1:${PORT}/" && break; sleep 0.1; done
PID="$(cat "${RUN}/pid")"; alive "${PID}" || fail "not running"
sleep 0.5; kill -9 "${MAVEN}"
gone "${PID}" || fail "the application outlived Maven"
ok "the application stops when Maven dies"
echo "All it-app.sh tests passed."
