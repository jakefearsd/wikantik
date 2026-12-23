#!/usr/bin/env bash
#
# it-app.sh - start and stop the wiki for one integration test module. The module's pom calls it before
# and after the tests; the wiki itself is started by bin/wikantik-run.sh, as in the container image.
#
# Usage: it-app.sh start RUN_DIR | stop RUN_DIR
#
# RUN_DIR (target/app) gets conf/ (empty: a module's settings are inside its WAR), app.log, logs/ and pid.
#
# Environment for start: IT_APP_WEBAPP (the unpacked WAR), IT_APP_PORT, IT_APP_CONTEXT (/name),
#   IT_APP_JAVA_OPTS, POSTGRES_* as in bin/wikantik-run.sh.
#   IT_APP_START_SECONDS (120), IT_APP_STOP_SECONDS (30): how long to wait before giving up.
#
# start returns when /api/health answers 200, and exits 1 with the end of the log when it does not. stop
# sends SIGTERM, then SIGKILL, to that process only. When the Maven that called start dies, the wiki stops.
set -euo pipefail

[[ $# == 2 ]] || { sed -n '3,17s/^# \{0,1\}//p' "$0" >&2; exit 2; }
ACTION="$1"; RUN="$2"
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
MARKER="-Dwikantik.it.run=${RUN}"

# The recorded process, if it is still the one this script started.
running() {
    local pid; pid="$(cat "${RUN}/pid" 2>/dev/null)" || return 1
    [[ "$(ps -o args= -ww -p "${pid}" 2>/dev/null)" == *"${MARKER}"* ]] && echo "${pid}"
}

stop() {
    local pid; pid="$(running)" || { rm -f "${RUN}/pid"; return 0; }
    kill "${pid}" 2>/dev/null || true
    for (( i = 0; i < ${IT_APP_STOP_SECONDS:-30} * 10; i++ )); do
        kill -0 "${pid}" 2>/dev/null || { rm -f "${RUN}/pid"; return 0; }
        sleep 0.1
    done
    echo "it-app.sh: process ${pid} did not stop, sending SIGKILL"
    kill -9 "${pid}" 2>/dev/null || true
    while kill -0 "${pid}" 2>/dev/null; do sleep 0.1; done
    rm -f "${RUN}/pid"
}

start() {
    stop
    mkdir -p "${RUN}/conf"
    local log="${RUN}/app.log" url="http://127.0.0.1:${IT_APP_PORT}${IT_APP_CONTEXT}/api/health"
    JAVA_OPTS="${IT_APP_JAVA_OPTS:-}" CATALINA_OPTS="" "${ROOT}/bin/wikantik-run.sh" "${IT_APP_WEBAPP}" "${RUN}/conf" \
        "${MARKER}" "-Dserver.port=${IT_APP_PORT}" "-Dserver.servlet.context-path=${IT_APP_CONTEXT}" \
        > "${log}" 2>&1 < /dev/null &
    local pid=$! maven="${PPID}"
    echo "${pid}" > "${RUN}/pid"
    ( while kill -0 "${pid}" && kill -0 "${maven}"; do sleep 1; done; kill "${pid}" ) > /dev/null 2>&1 < /dev/null &

    local end=$(( SECONDS + ${IT_APP_START_SECONDS:-120} ))
    while (( SECONDS < end )); do
        if [[ "$(curl -s -m 5 -o /dev/null -w '%{http_code}' "${url}" || true)" == 200 ]]; then
            echo "it-app.sh: process ${pid} answers on ${url}, log ${log}"
            return 0
        fi
        kill -0 "${pid}" 2>/dev/null || break
        sleep 0.2
    done
    echo "it-app.sh: no wiki on ${url}; the end of ${log}:" >&2
    tail -60 "${log}" >&2
    stop
    return 1
}

case "${ACTION}" in
    start) start ;;
    stop)  stop ;;
    *)     echo "it-app.sh: unknown action ${ACTION}" >&2; exit 2 ;;
esac
