#!/usr/bin/env bash
# Tests bin/local-app.sh and bin/redeploy.sh in a scratch copy laid out like the repository, with a stub java that serves
# /api/health on the given port and a stub migrate.sh. Touches no wiki, database or Tomcat of this machine.
# Usage: bin/tests/test-local-app.sh   One `ok:` line per case; the first failure exits 1. Takes a few seconds.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
fail() { echo "FAIL: $*" >&2; exit 1; }
ok()   { echo "ok: $*"; }
SB="$(mktemp -d)"; SB="$(cd "${SB}" && pwd -P)"
STARTED=()
cleanup() {
    # "|| true" below: most are gone by then, and under set -e a failing kill would end the trap, and the test, with 1.
    [[ ! -f "${SB}/run/wikantik.pid" ]] || STARTED+=("$(cat "${SB}/run/wikantik.pid")")
    local p; for p in "${STARTED[@]+"${STARTED[@]}"}"; do kill -9 "${p}" 2>/dev/null || true; done
    rm -rf "${SB:?}"; return 0
}
trap cleanup EXIT

mkdir -p "${SB}/bin/db" "${SB}/jdk/bin" "${SB}/wikantik-war/target" "${SB}/war/WEB-INF/lib" "${SB}/run/conf"
cp "${REPO_ROOT}"/bin/{local-app,redeploy,wikantik-run}.sh "${SB}/bin/"
: > "${SB}/run/conf/wikantik-custom.properties"
( cd "${SB}/war" && python3 -m zipfile -c "${SB}/wikantik-war/target/Wikantik.war" WEB-INF/ )
cat > "${SB}/bin/db/migrate.sh" <<S
#!/bin/sh
echo "migrate \${DB_NAME} \${PGUSER} \${PGHOST:-} \${PGPASSWORD:-}" >> "${SB}/calls.log"
[ "\${PGUSER}" != "\${MIGRATE_FAILS_FOR:-}" ] && [ "\${MIGRATE_FAILS_FOR:-}" != all ]
S
cat > "${SB}/jdk/bin/java" <<S
#!/usr/bin/env bash
if [[ "\$1" == -version ]]; then echo "openjdk version \"\${STUB_JAVA:-25.0.1}\"" >&2; exit 0; fi
echo "java \${POSTGRES_HOST} \${POSTGRES_PASSWORD}" >> "${SB}/calls.log"
[[ -z "\${STUB_DIES:-}" ]] || { echo "the reason"; exit 1; }
exec -a java python3 "${SB}/serve.py" "\$@"
S
cat > "${SB}/serve.py" <<'S'
import http.server, sys
opts = dict(a[2:].split('=', 1) for a in sys.argv[1:] if a.startswith('-D') and '=' in a)
class H(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        self.send_response(200); self.end_headers()
    def log_message(self, *a): pass
http.server.HTTPServer(('127.0.0.1', int(opts['server.port'])), H).serve_forever()
S
chmod +x "${SB}"/bin/*.sh "${SB}/bin/db/migrate.sh" "${SB}/jdk/bin/java"
printf "POSTGRES_PASSWORD='p|a&b'\n" > "${SB}/.env"
PORT="$(python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1",0)); print(s.getsockname()[1])')"
run() { # run SCRIPT ARGS... with settings in V=(..); sets RC, output in ${SB}/out
    local script="$1"; shift
    RC=0; : > "${SB}/calls.log"
    env -i PATH="${PATH}" HOME="${HOME}" JAVA_HOME="${SB}/jdk" WIKANTIK_LOCAL_PORT="${PORT}" "${V[@]+"${V[@]}"}" \
        "${SB}/bin/${script}" "$@" > "${SB}/out" 2>&1 || RC=$?
}
pid() { cat "${SB}/run/wikantik.pid" 2>/dev/null; }

V=(); run local-app.sh start
[[ ${RC} == 1 ]] && grep -q 'run bin/deploy-local.sh' "${SB}/out" || fail "start with nothing installed: ${RC} $(cat "${SB}/out")"
run local-app.sh status; [[ ${RC} == 3 ]] || fail "status when stopped: ${RC}"
run local-app.sh stop;   [[ ${RC} == 0 ]] || fail "stop when stopped: ${RC}"
ok "nothing installed, nothing running"

run redeploy.sh
[[ ${RC} == 0 ]] || fail "redeploy: ${RC} $(cat "${SB}/out")"
FIRST="$(pid)"; STARTED+=("${FIRST}"); kill -0 "${FIRST}" || fail "not running"
[[ "$(cat "${SB}/calls.log")" == $'migrate wikantik wikantik localhost p|a&b\njava localhost p|a&b' ]] || fail "calls: $(cat "${SB}/calls.log")"
run local-app.sh status; [[ ${RC} == 0 ]] && grep -q "process ${FIRST} on port ${PORT}" "${SB}/out" || fail "status: $(cat "${SB}/out")"
ok "redeploy installs, migrates, then starts, with the password from .env"

run local-app.sh start
[[ ${RC} == 1 ]] && grep -q "already runs as process ${FIRST}" "${SB}/out" || fail "a second start: ${RC} $(cat "${SB}/out")"
run local-app.sh install-war; [[ ${RC} == 1 ]] || fail "the WAR was replaced under a running wiki"
ok "a second start is refused and names the process"

echo "from the first run" >> "${SB}/run/logs/wikantik.out"
run redeploy.sh
[[ ${RC} == 0 && "$(pid)" != "${FIRST}" ]] || fail "second redeploy: ${RC} $(cat "${SB}/out")"
kill -0 "${FIRST}" 2>/dev/null && fail "the first wiki still runs"
STARTED+=("$(pid)")
grep -q 'from the first run' "${SB}/run/logs/wikantik.out.old" || fail "the console log was not kept"
ok "redeploy replaces the running wiki and keeps the last console log"

V=(MIGRATE_FAILS_FOR=wikantik); run redeploy.sh
[[ ${RC} == 0 ]] && grep -q '^migrate wikantik postgres' "${SB}/calls.log" || fail "no second try as postgres: ${RC} $(cat "${SB}/out")"
V=(MIGRATE_FAILS_FOR=all); run redeploy.sh
[[ ${RC} == 1 ]] && ! grep -q '^java' "${SB}/calls.log" || fail "started after failed migrations: ${RC}"
V=(); run local-app.sh status; [[ ${RC} == 3 ]] || fail "running after failed migrations"
mv "${SB}/bin/db/migrate.sh" "${SB}/bin/db/aside"; run local-app.sh migrate
[[ ${RC} == 0 ]] && grep -q 'WARNING.*NOT applied' "${SB}/out" || fail "without migrate.sh: ${RC} $(cat "${SB}/out")"
mv "${SB}/bin/db/aside" "${SB}/bin/db/migrate.sh"
ok "migrations fall back to postgres; when both fail nothing starts; a missing migrate.sh is a warning"

V=(STUB_DIES=1); T=${SECONDS}; run local-app.sh start
[[ ${RC} == 1 && $((SECONDS - T)) -lt 10 ]] && grep -q 'the reason' "${SB}/out" || fail "a dying start: ${RC} $(cat "${SB}/out")"
V=(STUB_JAVA=21.0.2); run local-app.sh start
[[ ${RC} == 1 ]] && grep -q 'JDK 25 or newer is required' "${SB}/out" || fail "JDK 21: ${RC} $(cat "${SB}/out")"
ok "a start that fails says why"

sleep 60 & OTHER=$!; STARTED+=("${OTHER}"); echo "${OTHER}" > "${SB}/run/wikantik.pid"
V=(); run local-app.sh stop
kill -0 "${OTHER}" 2>/dev/null || fail "stop killed a process that is not the wiki"
ok "a reused process id is left alone"

mkdir -p "${SB}/tomcat/tomcat-11"
bash -c 'exec -a "java -Dcatalina.base=$1 org.apache.catalina.startup.Bootstrap start" sleep 60' _ "${SB}/tomcat/tomcat-11" & OLD=$!
bash -c 'exec -a "java -Dcatalina.base=/elsewhere org.apache.catalina.startup.Bootstrap start" sleep 60' & ELSE=$!
STARTED+=("${OLD}" "${ELSE}"); sleep 0.3
run local-app.sh start
[[ ${RC} == 1 ]] && grep -q "old Tomcat still runs (process ${OLD} )" "${SB}/out" || fail "started beside the old Tomcat: ${RC} $(cat "${SB}/out")"
run local-app.sh stop
kill -0 "${OLD}" 2>/dev/null && fail "the old Tomcat still runs"
kill -0 "${ELSE}" 2>/dev/null || fail "a Tomcat from another folder was stopped"
ok "the old Tomcat of this checkout is stopped, others are not"

python3 "${SB}/serve.py" "-Dserver.port=${PORT}" & OTHER=$!; STARTED+=("${OTHER}")
until curl -s -o /dev/null "http://127.0.0.1:${PORT}/"; do sleep 0.1; done
run local-app.sh start
[[ ${RC} == 1 ]] && grep -q "port ${PORT} is in use" "${SB}/out" || fail "took another program for the wiki: ${RC} $(cat "${SB}/out")"
grep -q '^java' "${SB}/calls.log" && fail "a wiki was started on a taken port"
kill "${OTHER}"; wait "${OTHER}" 2>/dev/null || true
ok "another program on the port is not taken for the wiki"

rm "${SB}/wikantik-war/target/Wikantik.war"; run local-app.sh start; [[ ${RC} == 0 ]] || fail "start: $(cat "${SB}/out")"
P="$(pid)"; STARTED+=("${P}"); run redeploy.sh
[[ ${RC} == 1 ]] && kill -0 "${P}" || fail "redeploy without a build must not stop the wiki (${RC})"
run local-app.sh stop; run local-app.sh nonsense; [[ ${RC} == 2 ]] || fail "unknown command: ${RC}"
ok "redeploy without a WAR leaves the running wiki alone"
