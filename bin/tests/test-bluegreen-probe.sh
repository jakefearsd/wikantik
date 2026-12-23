#!/usr/bin/env bash
# Tests for bin/bluegreen-probe.sh: the PASS/WARN/FAIL lines, the written report and the exit codes (0 no FAIL, 1 a FAIL, 2 cannot probe).
# Stubbed: `ssh` is a shim first on PATH that never connects. It logs the remote command (the last argument) to
# $SSH_LOG and answers each probe command (docker ps/version/inspect/logs, daemon.json, systemd TimeoutStopUSec,
# NTP, .topology, df, free, api/health) from FIX_* variables with healthy defaults; FIX_SSH_DOWN=1 and
# FIX_DOCKER_DOWN=1 make it fail. Like docker, it answers `inspect` only for the containers named in the command
# and refuses a bare slot name for `logs`/`inspect` ("No such container"; real names are compose-generated), and
# it rejects `.HostConfig.StopTimeout` (the stop timeout lives in .Config). It exits 97 for any command it does
# not know, so a new remote command fails here until it is added. It does not parse or run the remote command.
# Usage: bin/tests/test-bluegreen-probe.sh   Output: one `ok:` line per case; the first failure exits 1.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "${REPO_ROOT}"

TMP="$(mktemp -d)"
trap 'rm -rf "${TMP}"' EXIT
fail() { echo "FAIL: $*" >&2; exit 1; }
ok()   { echo "ok: $*"; }

mkdir -p "${TMP}/shim"
cat > "${TMP}/shim/ssh" <<'SHIM'
#!/usr/bin/env bash
# Logs the remote command, then answers from FIX_* variables.
cmd="${*: -1}"
printf '%s\n' "${cmd}" >> "${SSH_LOG}"
if [[ "${FIX_SSH_DOWN:-0}" == 1 ]]; then echo "ssh: connect failed" >&2; exit 255; fi
default_daemon='{"shutdown-timeout": 60, "live-restore": true}'
default_ps='stk-wikantik-blue-1 wikantik-blue False\nstk-wikantik-green-1 wikantik-green False\n'
default_inspect='/stk-wikantik-blue-1 always 30\n/stk-wikantik-green-1 always 30\n'
default_logs='2026-12-05T10:00:00.000000000Z INFO Starting Servlet engine: [Apache Tomcat]\n2026-12-05T10:00:42.500000000Z INFO Acquired the lease at epoch 3 (fresh); promoting\n'
# Real names are compose-generated: a bare slot name is "No such container" to docker.
if [[ "${cmd}" == *docker* && "${FIX_DOCKER_DOWN:-0}" == 1 ]]; then exit 1; fi
if [[ "${cmd}" =~ docker\ (logs|inspect)(\ --timestamps)?\ (wikantik[-a-z]*)([[:space:]]|$) ]]; then
    echo "Error: No such container: ${BASH_REMATCH[3]}" >&2; exit 1
fi
case "${cmd}" in
    "true") ;;
    *"docker ps"*)            printf '%b' "${FIX_PS-${default_ps}}" ;;
    *"docker version"*)       echo "${FIX_DOCKER_VERSION-27.3.1}" ;;
    *"daemon.json"*)          echo "${FIX_DAEMON_JSON-${default_daemon}}" ;;
    *TimeoutStopUSec*)        echo "${FIX_TIMEOUT_STOP-1min 30s}" ;;
    *"docker inspect"*)
        # like docker: the stop timeout lives in .Config, and .HostConfig has no such key (template error, exit 1)
        if [[ "${cmd}" == *".HostConfig.StopTimeout"* ]]; then
            echo 'template parsing error: map has no entry for key "StopTimeout"' >&2; exit 1
        fi
        # like docker: answer only for the containers named on the command line
        while read -r n rest; do
            [[ -n "${n}" ]] || continue
            if [[ "${cmd}" == *" ${n#/} "* ]]; then echo "${n} ${rest}"; fi
        done <<<"$(printf '%b' "${FIX_INSPECT-${default_inspect}}")" ;;
    *NTPSynchronized*)        echo "${FIX_NTP-yes}" ;;
    *.topology*)              echo "${FIX_TOPOLOGY-bluegreen}" ;;
    *"df -Pk"*)               echo "${FIX_DF_KB-52428800}" ;;
    *"free -m"*)              echo "${FIX_FREE_MB-6000}" ;;
    *"docker logs"*)          printf '%b' "${FIX_LOGS-${default_logs}}" ;;
    *"api/health"*)           echo "${FIX_HEALTH_SECS-48}" ;;
    *) echo "unexpected command: ${cmd}" >&2; exit 97 ;;
esac
SHIM
chmod +x "${TMP}/shim/ssh"

cat > "${TMP}/probe.env" <<ENVFILE
REMOTE_HOST=test.example.invalid
REMOTE_USER=tester
REMOTE_REPO_DIR=/tmp/repo
REMOTE_PAGES_DIR=/tmp/pages
REMOTE_BACKUP_DIR=/tmp/backups
SSH_CONTROL_DIR=${TMP}/cm
ENVFILE

# run_probe [VAR=val ...] — sets RC and OUT; the ssh log is ${TMP}/ssh.log
run_probe() {
    : > "${TMP}/ssh.log"; rm -rf "${TMP}/out"
    set +e
    OUT="$(env PATH="${TMP}/shim:${PATH}" SSH_LOG="${TMP}/ssh.log" REMOTE_ENV_FILE="${TMP}/probe.env" "$@" \
        bin/bluegreen-probe.sh --out "${TMP}/out" 2>&1)"
    RC=$?
    set -e
}
has() {
    if ! grep -qE "$1" <<<"${OUT}"; then fail "expected /$1/ in output:
${OUT}"; fi
}

# 1 all good, blue/green
run_probe FIX_X=1
if [[ ${RC} -ne 0 ]]; then fail "good host: exit ${RC}:
${OUT}"; fi
has 'PASS.*Docker version.*27\.3\.1'
has 'PASS.*shutdown-timeout.*60'
has 'PASS.*live-restore.*true'
has 'PASS.*TimeoutStopSec.*1min 30s'
has 'PASS.*restart polic.*wikantik-blue=always'
has 'PASS.*stop grace.*wikantik-blue=30'
has 'PASS.*NTP.*yes'
has 'PASS.*topology.*bluegreen'
has 'PASS.*disk.*50'
has 'PASS.*memory.*6000'
has 'PASS.*boot-to-first-lease-read.*42'
ls "${TMP}"/out/probe-test.example.invalid-*.md >/dev/null || fail "no report file written"
grep -q 'Docker version' "${TMP}"/out/probe-*.md || fail "report file lacks the checks"
ok "good blue/green host: all PASS, report written"

# 2 read-only: no write command in the ssh log
if grep -Eq '(^|[ ;&|])(rm|mv|cp|tee|mkdir|touch|chmod|systemctl (restart|stop|start)|docker (run|rm|stop|start|restart|exec|kill|pull|compose)|sed -i)( |$)|[^2&]>[^&]' "${TMP}/ssh.log"; then
    fail "a write command reached ssh:
$(cat "${TMP}/ssh.log")"
fi
ok "no write command in the ssh log"

# 3 single mode: boot-to-health, WARN
run_probe FIX_TOPOLOGY=
if [[ ${RC} -ne 0 ]]; then fail "single host: exit ${RC}:
${OUT}"; fi
has 'PASS.*topology.*single'
has 'WARN.*single mode.*boot-to-health'
ok "single mode warns, exit 0"

# 4 failures give exit 1
run_probe FIX_NTP=no
[[ ${RC} -eq 1 ]] || fail "NTP off: exit ${RC}"
has 'FAIL.*NTP.*no'
run_probe "FIX_INSPECT=/stk-wikantik-blue-1 no 10\n/stk-wikantik-green-1 always 30\n"
[[ ${RC} -eq 1 ]] || fail "bad restart policy: exit ${RC}"
has 'FAIL.*restart polic.*wikantik-blue=no'
run_probe "FIX_DAEMON_JSON={}"
[[ ${RC} -eq 0 ]] || fail "missing daemon keys are WARN, got exit ${RC}"
has 'WARN.*shutdown-timeout'
has 'WARN.*live-restore'
ok "FAIL gives exit 1, missing daemon keys WARN"

run_probe FIX_NTP=
[[ ${RC} -eq 0 ]] || fail "unreadable NTP must be WARN: exit ${RC}"
has 'WARN.*NTP'
ok "unreadable timedatectl is WARN"

# boot figure: the LAST start line and the first lease line after it
run_probe "FIX_LOGS=2026-12-05T09:00:00.0Z INFO Starting Servlet engine\n2026-12-05T09:00:05.0Z INFO Acquired the lease at epoch 1\n2026-12-05T10:00:00.0Z INFO Starting Servlet engine\n2026-12-05T10:00:30.0Z INFO Acquired the lease at epoch 2\n"
has 'PASS.*boot-to-first-lease-read.*wikantik-blue=30\.0s'
has 'only the active slot'
run_probe "FIX_LOGS=2026-12-05T10:00:00.0Z {\"message\":\"Starting WikantikApplication using Java 25\"}\n2026-12-05T10:00:07.0Z {\"message\":\"Acquired the lease at epoch 2 (fresh); promoting\"}\n"
has 'PASS.*boot-to-first-lease-read.*wikantik-blue=7\.0s'

run_probe "FIX_LOGS=2026-12-05T10:00:50.0Z INFO Acquired the lease at epoch 1\n2026-12-05T10:00:00.0Z INFO Starting Servlet engine\n"
has 'WARN.*boot-to-first-lease-read.*unmeasured'
ok "boot figure uses the last start line; no lease after it is unmeasured"

# only the Wikantik app services count: a stopped one-off (restart no) and a db with no StopTimeout are not verdicts
run_probe "FIX_PS=stk-wikantik-blue-1 wikantik-blue False\nstk-wikantik-green-1 wikantik-green False\nstk-wikantik-run-9 wikantik True\nstk-db-1 db False\n" \
    "FIX_INSPECT=/stk-wikantik-blue-1 always 30\n/stk-wikantik-green-1 always 30\n/stk-wikantik-run-9 no 10\n/stk-db-1 always <nil>\n"
if [[ ${RC} -ne 0 ]]; then fail "one-off and db containers changed the verdict: exit ${RC}:
${OUT}"; fi
has 'PASS.*restart policies'
has 'PASS.*stop grace periods'
if grep -qE 'stk-wikantik-run-9|run-9|db=' <<<"${OUT}"; then fail "a non-app container was reported:
${OUT}"; fi
ok "one-off and non-app containers are ignored"

# the stack is found by its compose working-dir label, never by a name substring
run_probe FIX_X=1
grep -q 'docker ps .*com.docker.compose.project.working_dir=/tmp/repo' "${TMP}/ssh.log" || fail "container list is not scoped to the stack's project dir"
if grep -qE "name=wikantik" "${TMP}/ssh.log"; then fail "a name substring filter reached docker"; fi
run_probe FIX_PS= FIX_INSPECT=
has 'WARN.*restart policies.*no containers'
ok "stack scoped by label; an empty container list is a WARN, not a docker failure"

# dead docker daemon: exit 2
run_probe FIX_DOCKER_DOWN=1
[[ ${RC} -eq 2 ]] || fail "dead docker: exit ${RC}:
${OUT}"
if grep -qE 'PASS|FAIL' <<<"${OUT}" && ! grep -q 'did not answer' <<<"${OUT}"; then fail "verdict without docker"; fi
ok "docker failure is exit 2"

# 5 ssh down: exit 2, never PASS
run_probe FIX_SSH_DOWN=1
[[ ${RC} -eq 2 ]] || fail "ssh down: exit ${RC}:
${OUT}"
if grep -q 'PASS' <<<"${OUT}"; then fail "PASS printed with ssh down"; fi
ok "ssh failure is exit 2 with no PASS"

# 6 --help and missing env
OUT="$(bin/bluegreen-probe.sh --help)" || fail "--help failed"
has 'bluegreen-probe'
set +e; REMOTE_ENV_FILE="${TMP}/nope.env" bin/bluegreen-probe.sh >/dev/null 2>&1; RC=$?; set -e
[[ ${RC} -eq 2 ]] || fail "missing env file: exit ${RC}"
ok "help and missing env file"

echo "all bluegreen-probe tests passed"
