#!/usr/bin/env bash
#
# local-app.sh - run the wiki on this workstation, from the folder run/ of this checkout.
#
# Usage: bin/local-app.sh start|stop|restart|status|install-war|migrate
#        bin/local-app.sh --help
#
#   start        start the installed WAR in the background and wait until it answers; refuses a second start
#   stop         ask it to stop and wait until it has (up to 45 s; never kills it). Also stops a Tomcat that an older
#                bin/deploy-local.sh left running in tomcat/tomcat-11.
#   restart      stop, then start
#   status       one line; exit 0 when it runs, 3 when it does not
#   install-war  copy wikantik-war/target/Wikantik.war to run/ (stop first: the running wiki reads those files)
#   migrate      apply pending database migrations, as POSTGRES_USER, else as the postgres superuser
#
# First-time setup is bin/deploy-local.sh; after a build, bin/redeploy.sh does stop, install-war, migrate and start.
#
# Folder run/ (not in git): conf/ your settings, data/ the search index and ontology store, Wikantik.war and its unpacked
#   copy, wikantik.pid, logs/ with wikantik.out (console; the previous run's is wikantik.out.old), wikantik.log,
#   security.log and access.<date>.log.
# Environment, also read from .env: POSTGRES_HOST (localhost), POSTGRES_PORT (5432), POSTGRES_DB, POSTGRES_USER (both
#   wikantik), POSTGRES_PASSWORD; JAVA_HOME (JDK 25+), JAVA_OPTS; WIKANTIK_LOCAL_PORT (8080).
# Exit codes: 0 done, 1 failed, 2 wrong arguments, 3 status: not running.
set -euo pipefail

case "${1:-}" in
    -h|--help) awk '/^#!/{next} !/^#/{exit} {sub(/^# ?/,""); print}' "$0"; exit 0 ;;
esac

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
RUN_DIR="${ROOT}/run"
PID_FILE="${RUN_DIR}/wikantik.pid"
OUT="${RUN_DIR}/logs/wikantik.out"
die() { echo "ERROR: $*" >&2; exit 1; }

if [[ -f "${ROOT}/.env" ]]; then
    set -a
    # shellcheck disable=SC1091
    source "${ROOT}/.env"
    set +a
fi
PORT="${WIKANTIK_LOCAL_PORT:-8080}"
export POSTGRES_HOST="${POSTGRES_HOST:-localhost}" POSTGRES_PORT="${POSTGRES_PORT:-5432}"
export POSTGRES_DB="${POSTGRES_DB:-wikantik}" POSTGRES_USER="${POSTGRES_USER:-wikantik}"
export POSTGRES_PASSWORD="${POSTGRES_PASSWORD:-}"

# The wiki's process id, if the recorded process is still this checkout's wiki.
running() {
    local pid; pid="$(cat "${PID_FILE}" 2>/dev/null)" || return 1
    [[ "$(ps -ww -o args= -p "${pid}" 2>/dev/null)" == *"-Dserver.tomcat.basedir=${RUN_DIR} "* ]] && echo "${pid}"
}

# Processes of the Tomcat that older versions of deploy-local.sh installed.
old_tomcat() {
    local dir pid; dir="$(cd "${ROOT}/tomcat/tomcat-11" 2>/dev/null && pwd -P)" || return 0
    for pid in $(pgrep -f 'org.apache.catalina.startup.Bootstrap' || true); do
        [[ "$(ps -ww -o args= -p "${pid}" 2>/dev/null)" == *"-Dcatalina.base=${dir} "* ]] && echo "${pid}"
    done
    return 0
}

wait_gone() { # wait_gone SECONDS PID...
    local seconds="$1"; shift
    for (( i = 0; i < seconds * 5; i++ )); do
        kill -0 "$@" 2>/dev/null || return 0
        sleep 0.2
    done
    return 1
}

stop() {
    local pid
    for pid in $(old_tomcat); do
        echo "Stopping the old Tomcat (process ${pid})..."
        kill "${pid}"
        wait_gone 45 "${pid}" || die "the old Tomcat, process ${pid}, did not stop within 45 s; not starting a wiki beside it"
    done
    pid="$(running)" || { rm -f "${PID_FILE}"; echo "The wiki is not running."; return 0; }
    echo "Stopping the wiki (process ${pid})..."
    kill "${pid}"
    # A second wiki beside a stopping one could not open the ontology store and would start half-broken.
    wait_gone 45 "${pid}" || die "process ${pid} did not stop within 45 s; look at ${OUT}, then stop it yourself"
    rm -f "${PID_FILE}"
}

start() {
    local pid java=java major
    [[ -z "$(old_tomcat)" ]] || die "the old Tomcat still runs (process $(old_tomcat | tr '\n' ' ')); run: bin/local-app.sh stop"
    if pid="$(running)"; then die "the wiki already runs as process ${pid}; use restart"; fi
    [[ -f "${RUN_DIR}/Wikantik.war" && -d "${RUN_DIR}/conf" ]] || die "nothing is installed in ${RUN_DIR}; run bin/deploy-local.sh"
    [[ -z "${JAVA_HOME:-}" ]] || java="${JAVA_HOME}/bin/java"
    command -v "${java}" >/dev/null || die "java not found (${java}); JDK 25 or newer is required"
    major="$("${java}" -version 2>&1 | awk -F'"' '/version/{print $2; exit}' | cut -d. -f1)"
    [[ "${major}" =~ ^[0-9]+$ && "${major}" -ge 25 ]] || die "JDK 25 or newer is required, ${java} is version ${major:-unknown}"

    # Whatever answers there would be taken for this wiki.
    if (exec 3<>"/dev/tcp/127.0.0.1/${PORT}") 2>/dev/null; then die "port ${PORT} is in use by another program; stop it, or set WIKANTIK_LOCAL_PORT"; fi

    mkdir -p "${RUN_DIR}/logs"
    [[ ! -f "${OUT}" ]] || mv -f "${OUT}" "${OUT}.old"
    nohup "${ROOT}/bin/wikantik-run.sh" "${RUN_DIR}/Wikantik.war" "${RUN_DIR}/conf" "-Dserver.port=${PORT}" \
        > "${OUT}" 2>&1 < /dev/null &
    pid=$!
    echo "${pid}" > "${PID_FILE}"
    echo "Starting the wiki (process ${pid}, console output in ${OUT})..."
    for (( i = 0; i < 600; i++ )); do
        if [[ "$(curl -s -m 5 -o /dev/null -w '%{http_code}' "http://127.0.0.1:${PORT}/api/health" || true)" == 200 ]] \
                && kill -0 "${pid}" 2>/dev/null; then
            echo "The wiki answers on http://localhost:${PORT}/"
            return 0
        fi
        kill -0 "${pid}" 2>/dev/null || { rm -f "${PID_FILE}"; tail -30 "${OUT}" >&2; die "the wiki did not start; the end of ${OUT} is above"; }
        sleep 0.2
    done
    die "process ${pid} runs, but does not answer on port ${PORT} after 120 s; look at ${OUT}"
}

install_war() {
    local war="${ROOT}/wikantik-war/target/Wikantik.war"
    [[ -f "${war}" ]] || die "${war} not found. Run: mvn clean install -DskipTests -T 1C"
    if running >/dev/null; then die "the wiki is running from the files this replaces; stop it first"; fi
    mkdir -p "${RUN_DIR}"
    cp "${war}" "${RUN_DIR}/Wikantik.war.new"
    mv -f "${RUN_DIR}/Wikantik.war.new" "${RUN_DIR}/Wikantik.war"
    echo "Installed ${war}."
}

migrate() {
    local script="${ROOT}/bin/db/migrate.sh"
    if [[ ! -f "${script}" ]]; then
        echo "WARNING: ${script} not found: pending migrations were NOT applied." >&2
        return 0
    fi
    echo "Applying pending migrations to ${POSTGRES_DB} as ${POSTGRES_USER}..."
    # The app role owns the tables. The superuser is for the rare migration that needs one (CREATE EXTENSION).
    DB_NAME="${POSTGRES_DB}" PGHOST="${POSTGRES_HOST}" PGPORT="${POSTGRES_PORT}" PGUSER="${POSTGRES_USER}" \
        PGPASSWORD="${POSTGRES_PASSWORD}" "${script}" && return 0
    echo "Trying again as postgres..."
    DB_NAME="${POSTGRES_DB}" PGPORT="${POSTGRES_PORT}" PGUSER=postgres "${script}" || die "the migrations failed; the wiki was not started"
}

[[ $# == 1 ]] || { echo "Usage: bin/local-app.sh start|stop|restart|status|install-war|migrate (see --help)" >&2; exit 2; }
case "$1" in
    start)       start ;;
    stop)        stop ;;
    restart)     stop; start ;;
    status)      if pid="$(running)"; then echo "running as process ${pid} on port ${PORT}"; else echo "not running"; exit 3; fi ;;
    install-war) install_war ;;
    migrate)     migrate ;;
    *)           echo "ERROR: unknown command '$1' (see --help)" >&2; exit 2 ;;
esac
