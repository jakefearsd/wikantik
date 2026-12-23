#!/usr/bin/env bash
#
# bin/e2e/bluegreen-e2e.sh — end-to-end test of the blue/green topology (stage D, spec D8 "End to
# end"): the real bin/bluegreen.sh against real containers on this workstation.
#
# What it does, in its own compose project `wikantik-bge2e` on host port 18090, with the locally
# built image wikantik:latest (bin/container.sh build) and embeddings off:
#    1. single:   start db + the single `wikantik` container; wait until it serves.
#    2. enable:   bluegreen.sh enable -> wikantik-blue active, wikantik-green a healthy standby,
#                 the single container gone, the proxy serving.
#    3. release:  bluegreen.sh release wikantik:e2e-next (the same image under a new tag, or BGE2E_NEXT_IMAGE) while a
#                 background loop GETs /api/health and /api/pages/Main through the proxy every
#                 200 ms; every non-200 answer is a read failure and the count must be 0.
#    4. rollback: bluegreen.sh rollback (reads counted again, reported, not asserted).
#    5. crash:    SIGKILL the active slot's JVM -> the other slot is active within 90 s, and Docker
#                 restarts the killed one (restart: always), which comes back as the standby.
#    6. reboot:   `docker restart` both slots at once -> exactly one is active within 120 s and the
#                 other is a healthy standby; never two answering readiness 200.
#    7. hostrestart: a host reboot as Docker sees it, on ALL the project's containers (db, proxy, both
#                 slots) at once, started with no ordering (Docker ignores depends_on at boot): a clean
#                 `docker stop` of all, then `docker kill` of all, then `docker kill` of all again at once
#                 (inside the 30-minute window). After each start-all, within 180 s: exactly one active
#                 slot and it is the one that was active, the other a standby, the lease hold false, and
#                 /api/pages/Main served through the proxy; after each hard cycle the lease row's
#                 last_unplanned_takeover (armed by the crash step) is unchanged. A slot that exits while it boots before
#                 Postgres is ready is `docker start`ed again within the budget (logged). The slots run
#                 different versions (overlay: -Dwikantik.ha.version=e2e-blue / e2e-green).
#    8. proxy:    a request through the proxy with CF-Connecting-IP: 203.0.113.7 and
#                 X-Forwarded-Proto: https is logged by Tomcat's access log with client 203.0.113.7,
#                 and is seen as secure (see "secure observable" below).
#    9. disable:  bluegreen.sh disable -> the single container serves; no proxy or slot container is
#                 left.
# Everything it created is removed on every exit (success, failure, Ctrl-C): `down -v` of its own
# project, the scratch folder, and the image tags it set (put back as they were).
#
# Real-tool notes (observed on Docker 29.1.3, Compose 5.1.0):
#   - `docker kill` is a manual stop for Docker's restart policy: the container stays exited (137,
#     RestartCount 0) and never comes back. A crash is therefore simulated by SIGKILLing the slot's
#     JVM from the host PID namespace (`docker run --rm --pid=host … kill -9 <pid>`, after checking that
#     the pid's cgroup still names the slot's container, using the proxy's
#     caddy image, which is already local), which is what an OOM kill or a JVM crash looks like to
#     Docker: it restarts the container.
#   - Secure observable: Tomcat sets the `Secure` flag on the JSESSIONID cookie exactly when
#     request.isSecure() is true, i.e. when RemoteIpValve accepted X-Forwarded-Proto: https from the
#     proxy (a 172.16/12 address, one of its internalProxies). GET /wiki/Main creates a session, so the
#     check asks it twice: with the header the cookie must carry `Secure`, without it must not.
#   - Access log: Tomcat's AccessLogValve writes /opt/wikantik/logs/access.<date>.log (up to 2.9.26: /usr/local/tomcat/logs)
#     inside the container, buffered (a line shows within seconds); the check finds the request by a unique
#     User-Agent in either slot's log and compares the first field with 203.0.113.7.
#
# Compose files: bluegreen.sh always runs `docker compose -f docker-compose.yml -f
# docker-compose.prod.yml -f docker-compose.bluegreen.yml` in its project folder, and the e2e needs
# bin/e2e/bluegreen-e2e.overlay.yml applied last (its `!reset` of the db port only works in a real
# compose merge). So the scratch project folder holds copies of the three real files and the overlay
# under compose/, and its docker-compose.yml is a compose `include` of those four, merged in that
# order; its docker-compose.prod.yml and docker-compose.bluegreen.yml are empty placeholders. The
# resolved model is identical to `-f base -f prod -f bluegreen -f overlay` (checked when written).
#
# Usage: bin/e2e/bluegreen-e2e.sh [--keep]
#   --keep     leave the stack, the scratch folder and the tags in place for inspection (the commands
#              that remove them are printed)
#   -h, --help this text
#
# Needs: Docker with compose, curl, flock, the image wikantik:latest (bin/container.sh build) or the image named by
# BGE2E_IMAGE (bin/run-tests.sh --all sets it to the image it built from HEAD's WAR), and the
# pgvector and caddy images of the compose files (pulled when missing). BGE2E_NEXT_IMAGE names another
# image for the release step, to test two versions side by side (default: the same image). Run through
# `bin/run-tests.sh --module bluegreen` (also run by --all). Takes about 5 minutes.
# Evidence of each run (step timings, read logs, bluegreen.sh output, container logs on failure) is
# kept in target/bluegreen-e2e-logs/ (replaced by the next run).
#
# Exit codes: 0 every check passed; 1 a check failed or a step could not run; 2 usage error.
set -uo pipefail

PROG="bluegreen-e2e"
REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
PROJECT="wikantik-bge2e"
PORT=18090
BASE="http://localhost:${PORT}"
PAGE_PATH="/api/pages/Main"
CLIENT_IP="203.0.113.7"
WORK="${REPO}/target/bluegreen-e2e"
LOGS="${REPO}/target/bluegreen-e2e-logs"
# Host-wide, not per checkout: the project name, the port and the image tags are host-wide, so a run from a
# second worktree must not clean up (or tear down) a live one.
LOCK="${XDG_RUNTIME_DIR:-/tmp}/wikantik-bge2e.lock"
KEEP=0

usage() { awk '/^#!/{next} !/^#/{exit} {sub(/^# ?/,""); print}' "$0"; }
while (( $# )); do
    case "$1" in
        --keep) KEEP=1; shift ;;
        -h|--help) usage; exit 0 ;;
        *) echo "${PROG}: unknown argument: $1 (try --help)" >&2; exit 2 ;;
    esac
done

# The developer's shell must not leak into the scratch project: compose lets exported variables win
# over the project's .env (a WIKANTIK_HOST_PORT or POSTGRES_PASSWORD there would retarget the stack).
for v in $(compgen -e); do
    case "${v}" in
        WIKANTIK_*|POSTGRES_*|BACKUP_*|DB_HOST_BIND|MAIL_*|MCP_*|PROXY_*|COMPOSE_*|HEALTH_TIMEOUT|READY_TIMEOUT|LEASE_SECONDS|PROMOTE_TIMEOUT|BLUEGREEN_*)
            unset "${v}" ;;
    esac
done
export COMPOSE_PROJECT_NAME="${PROJECT}"
# A 15 s lease (the HA IT's period) instead of the production 30 s: the crash takeover and every boot that
# waits out an unreleased lease finish in half the time. The slots get it through the scratch .env JAVA_OPTS
# below; bluegreen.sh is told the same period, and polls every second instead of every two.
E2E_LEASE_SECONDS=15
export LEASE_SECONDS="${E2E_LEASE_SECONDS}" BLUEGREEN_POLL=1

T0="$(date +%s%3N)"
now_ms()  { date +%s%3N; }
elapsed() { local ms=$(( $(now_ms) - T0 )); printf '%d.%d' $(( ms / 1000 )) $(( ms % 1000 / 100 )); }
say()     { printf '[%7ss] %s\n' "$(elapsed)" "$*"; }

BG=("${REPO}/bin/bluegreen.sh" --project-dir "${WORK}")
COMPOSE_FILES=(-f docker-compose.yml -f docker-compose.prod.yml -f docker-compose.bluegreen.yml)
dc() { ( cd "${WORK}" && docker compose "${COMPOSE_FILES[@]}" "$@" ); }

# ---------- results ----------

STEP_NAMES=()
STEP_RESULTS=()
STEP_SECS=()
STEP_NOTES=()
SUMMARY_EXTRA=""
FAILURES=()
STEP=""
STEP_T0=0
STEP_FAILED=0

step_begin() { STEP="$1"; STEP_T0="$(now_ms)"; STEP_FAILED=0; say "=== ${STEP}: $2"; }
step_end() {  # step_end NOTE
    local secs result=PASS
    secs="$(( ( $(now_ms) - STEP_T0 ) / 100 ))"
    secs="$(( secs / 10 )).$(( secs % 10 ))"
    if (( STEP_FAILED )); then result=FAIL; fi
    STEP_NAMES+=("${STEP}"); STEP_RESULTS+=("${result}"); STEP_SECS+=("${secs}"); STEP_NOTES+=("${1:-}")
    say "=== ${STEP}: ${result} (${secs}s) ${1:-}"
}
# check_fail MSG — a failed check: recorded, the run goes on (later steps still mean something).
check_fail() { FAILURES+=("${STEP}: $*"); STEP_FAILED=1; say "FAIL ${STEP}: $*"; }
# abort MSG — a failed step that later steps depend on: recorded, then the run ends (teardown runs).
abort() {
    check_fail "$*"
    step_end "(aborted)"
    exit 1
}

# ---------- containers and probes ----------

cid_of() { dc ps -a -q "$1" 2>/dev/null | head -1; }

# probe SVC — sets R_STATE (absent|running|exited|…), R_HEALTH, R_READY (HTTP codes, 000 = no answer)
# and R_ROLE (from the readiness body), asking from inside the container as bluegreen.sh does.
probe() {
    local cid out
    R_STATE=absent; R_HEALTH=000; R_READY=000; R_ROLE=""
    cid="$(cid_of "$1")"
    [[ -n "${cid}" ]] || return 0
    R_STATE="$(docker inspect -f '{{.State.Status}}' "${cid}" 2>/dev/null || echo unknown)"
    [[ "${R_STATE}" == running ]] || return 0
    out="$(docker exec "${cid}" curl -s -o /dev/null -m 5 -w '%{http_code}' http://localhost:8080/api/health 2>/dev/null)" || true
    [[ "${out}" =~ ^[0-9]{3}$ ]] && R_HEALTH="${out}"
    out="$(docker exec "${cid}" curl -s -m 5 -w '\n%{http_code}' http://localhost:8080/api/health/ready 2>/dev/null)" || true
    [[ "${out##*$'\n'}" =~ ^[0-9]{3}$ ]] && R_READY="${out##*$'\n'}"
    if [[ "${out}" =~ \"role\"[[:space:]]*:[[:space:]]*\"([a-z]+)\" ]]; then R_ROLE="${BASH_REMATCH[1]}"; fi
}

# slots_now — sets ACTIVE (the one slot answering readiness 200, or empty), STANDBY (a slot that is a
# healthy standby: health 200, readiness 503, role standby; or empty), NREADY, and SLOTS_DESC.
slots_now() {
    local s
    ACTIVE=""; STANDBY=""; NREADY=0; SLOTS_DESC=""
    for s in wikantik-blue wikantik-green; do
        probe "${s}"
        SLOTS_DESC+="${s}=${R_STATE}/h${R_HEALTH}/r${R_READY}${R_ROLE:+/${R_ROLE}} "
        if [[ "${R_READY}" == 200 ]]; then ACTIVE="${s}"; NREADY=$(( NREADY + 1 )); fi
        if [[ "${R_HEALTH}" == 200 && "${R_READY}" == 503 && "${R_ROLE}" == standby ]]; then STANDBY="${s}"; fi
    done
}

TWO_WRITERS_SEEN=0
# wait_roles TIMEOUT WANT_ACTIVE WANT_STANDBY — poll until the active slot is WANT_ACTIVE (or any one
# when "any") and, unless WANT_STANDBY is "-", the other is a healthy standby (WANT_STANDBY or "other").
# Two slots answering readiness 200 at once is a failure of its own (two writers). Sets WAITED_S.
wait_roles() {
    local timeout="$1" want_a="$2" want_s="$3" start ok
    start="$(now_ms)"
    while true; do
        slots_now
        if (( NREADY > 1 )); then
            if (( ! TWO_WRITERS_SEEN )); then check_fail "two slots answered readiness 200 at once: ${SLOTS_DESC}"; fi
            TWO_WRITERS_SEEN=1
        fi
        ok=0
        if (( NREADY == 1 )) && [[ "${want_a}" == any || "${ACTIVE}" == "${want_a}" ]]; then
            ok=1
            if [[ "${want_s}" != - ]]; then
                if [[ -z "${STANDBY}" || "${STANDBY}" == "${ACTIVE}" ]]; then ok=0; fi
                if [[ "${want_s}" != other && "${STANDBY}" != "${want_s}" ]]; then ok=0; fi
            fi
        fi
        WAITED_S="$(( ( $(now_ms) - start ) / 1000 ))"
        if (( ok )); then return 0; fi
        if (( WAITED_S >= timeout )); then return 1; fi
        sleep 0.5
    done
}

# http_code PATH — one GET through the published port.
http_code() { curl -s -o /dev/null -m 40 -w '%{http_code}' "${BASE}$1" 2>/dev/null || true; }

wait_http() {  # wait_http TIMEOUT PATH…
    local timeout="$1" deadline p all; shift
    deadline=$(( SECONDS + timeout ))
    while true; do
        all=1
        for p in "$@"; do [[ "$(http_code "${p}")" == 200 ]] || all=0; done
        (( all )) && return 0
        (( SECONDS >= deadline )) && return 1
        sleep 1
    done
}

# ---------- the read loop ----------

READS_PID=""
READS_NAME=""
reads_start() {  # reads_start NAME — GET /api/health and the page through the proxy every 200 ms
    READS_NAME="$1"
    local log="${LOGS}/reads-$1.log" stop="${LOGS}/reads-$1.stop"
    : > "${log}"; rm -f "${stop}"
    (
        trap '' HUP
        while [[ ! -f "${stop}" ]]; do
            for p in /api/health "${PAGE_PATH}"; do
                out="$(curl -s -m 40 -w '\n%{http_code} %{time_total}' "${BASE}${p}" 2>/dev/null)" || true
                tail="${out##*$'\n'}"
                code="${tail%% *}"; t="${tail#* }"
                [[ "${code}" =~ ^[0-9]{3}$ ]] || { code=000; t=0; }
                line="$(date +%s%3N) ${p} ${code} ${t}"
                if [[ "${code}" != 200 ]]; then
                    body="${out%$'\n'*}"; body="${body//$'\n'/ }"
                    line+=" body=${body:0:200}"
                fi
                printf '%s\n' "${line}" >> "${log}"
            done
            sleep 0.2
        done
    ) &
    READS_PID=$!
}
# reads_stop — sets READS_TOTAL, READS_FAILED, READS_MAX_S (longest single answer, seconds).
reads_stop() {
    local log="${LOGS}/reads-${READS_NAME}.log"
    [[ -n "${READS_PID}" ]] || return 0
    touch "${LOGS}/reads-${READS_NAME}.stop"
    wait "${READS_PID}" 2>/dev/null || true
    rm -f "${LOGS}/reads-${READS_NAME}.stop"
    READS_PID=""
    READS_TOTAL="$(wc -l < "${log}" | tr -d ' ')"
    READS_FAILED="$(awk '$3 != 200' "${log}" | wc -l | tr -d ' ')"
    READS_MAX_S="$(awk 'BEGIN{m=0} {if ($4+0 > m) m=$4+0} END{printf "%.2f", m}' "${log}")"
    say "reads (${READS_NAME}): ${READS_TOTAL} requests, ${READS_FAILED} not 200, longest answer ${READS_MAX_S}s (${log})"
    if (( READS_FAILED > 0 )); then
        awk '$3 != 200' "${log}" | head -10 | sed 's/^/    /'
    fi
}

# run_bg ARGS… — bluegreen.sh with its output shown and kept; sets BG_RC.
run_bg() {
    say "\$ bluegreen.sh $*"
    "${BG[@]}" "$@" 2>&1 | tee -a "${LOGS}/bluegreen-output.log" | sed 's/^/    /'
    BG_RC=${PIPESTATUS[0]}
}

# ---------- setup and teardown ----------

TAGS=(wikantik:blue wikantik:green wikantik:e2e-next wikantik:latest)
declare -A ORIG_TAG=()
IMG=""
CLEANUP_IMG=""
STARTED=0

# remove_work — the scratch folder; the app writes root-owned files into the bind-mounted page folder
# (OLD/ versions), which only a container can delete.
remove_work() {
    [[ -d "${WORK}" ]] || return 0
    if ! rm -rf "${WORK}" 2>/dev/null; then
        if [[ -n "${CLEANUP_IMG}" ]]; then
            docker run --rm --network none -v "${WORK}:/w" --entrypoint sh "${CLEANUP_IMG}" \
                -c 'rm -rf /w/* /w/.[!.]* /w/..?*' >/dev/null 2>&1 || true
        fi
        rm -rf "${WORK}" 2>/dev/null || true
    fi
    [[ ! -d "${WORK}" ]] || say "WARN could not remove ${WORK} completely (root-owned files); remove it by hand."
}

project_down() {
    if [[ -f "${WORK}/docker-compose.yml" ]]; then
        dc --profile '*' down -v --remove-orphans --timeout 30 >/dev/null 2>&1 || true
    fi
    # File-less fallback (a leftover from a killed run whose scratch folder is gone): compose finds the
    # project by its label. Run from an empty folder, so no compose file lying around is picked up.
    local empty
    empty="$(mktemp -d)" || return 0
    ( cd "${empty}" && docker compose -p "${PROJECT}" down -v --remove-orphans --timeout 30 >/dev/null 2>&1 ) || true
    rmdir "${empty}" 2>/dev/null || true
}

leftovers() {
    {
        docker ps -a -q --filter "label=com.docker.compose.project=${PROJECT}"
        docker volume ls -q --filter "label=com.docker.compose.project=${PROJECT}"
        docker network ls -q --filter "label=com.docker.compose.project=${PROJECT}"
    } 2>/dev/null
}

# shellcheck disable=SC2317  # called from the EXIT trap
collect_diagnostics() {
    local s cid
    say "collecting diagnostics into ${LOGS}"
    "${BG[@]}" status > "${LOGS}/status-at-failure.txt" 2>&1 || true
    cp -f "${WORK}/.bluegreen.log" "${LOGS}/bluegreen.log" 2>/dev/null || true
    for s in db wikantik wikantik-blue wikantik-green proxy; do
        cid="$(cid_of "${s}")"
        [[ -n "${cid}" ]] && docker logs --tail 400 "${cid}" > "${LOGS}/container-${s}.log" 2>&1
    done
    return 0
}

# shellcheck disable=SC2317  # the EXIT trap
teardown() {
    local rc=$?
    # A second signal must not cut the teardown short.
    trap - EXIT
    trap '' INT TERM HUP
    set +e
    if [[ -n "${READS_PID}" ]]; then reads_stop; fi
    if (( STARTED )); then
        cp -f "${WORK}/.bluegreen.log" "${LOGS}/bluegreen.log" 2>/dev/null
        if (( rc != 0 || ${#FAILURES[@]} > 0 )); then collect_diagnostics; fi
    fi
    if (( KEEP )); then
        say "--keep: left in place. Remove with:"
        say "  (cd ${WORK} && docker compose ${COMPOSE_FILES[*]} --profile '*' down -v --remove-orphans)"
        say "  docker run --rm -v ${WORK}:/w --entrypoint sh ${CLEANUP_IMG:-wikantik:latest} -c 'rm -rf /w/*' && rm -rf ${WORK}"
    elif (( STARTED )); then
        say "teardown: removing the ${PROJECT} project (containers, volumes, network), the scratch folder and the tags this run set."
        project_down
        remove_work
        # A tag goes back to what it was only when it still names the image this run used: one that changed
        # meanwhile (a developer rebuilt wikantik:latest mid-run) is someone else's and is left alone.
        local t cur
        for t in "${TAGS[@]}"; do
            cur="$(docker image inspect -f '{{.Id}}' "${t}" 2>/dev/null || true)"
            [[ "${cur}" == "${ORIG_TAG[${t}]:-}" ]] && continue
            if [[ "${cur}" != "${IMG}" && "${cur}" != "${NEXT:-${IMG}}" ]]; then
                say "WARN ${t} changed during the run (now ${cur:-absent}); left as it is."
                continue
            fi
            if [[ -n "${ORIG_TAG[${t}]:-}" ]]; then
                docker tag "${ORIG_TAG[${t}]}" "${t}" >/dev/null 2>&1 || say "WARN could not put ${t} back on ${ORIG_TAG[${t}]}"
            else
                docker image rm "${t}" >/dev/null 2>&1 || say "WARN could not remove the tag ${t}"
            fi
        done
        if [[ -n "$(leftovers)" ]]; then
            say "ERROR teardown left resources of ${PROJECT}:"; leftovers | sed 's/^/    /'
            rc=1
        fi
    fi
    # The summary.
    {
        echo
        echo "---------- ${PROG} summary ----------"
        local i
        for i in "${!STEP_NAMES[@]}"; do
            printf '%-4s %-9s %7ss  %s\n' "${STEP_RESULTS[$i]}" "${STEP_NAMES[$i]}" "${STEP_SECS[$i]}" "${STEP_NOTES[$i]}"
        done
        if (( ${#FAILURES[@]} )); then
            echo "Failures:"
            printf '  - %s\n' "${FAILURES[@]}"
        fi
        [[ -z "${SUMMARY_EXTRA}" ]] || echo "${SUMMARY_EXTRA}"
        echo "Total: $(elapsed)s. Evidence: ${LOGS}"
    } | tee "${LOGS}/summary.txt" 2>/dev/null
    if (( rc == 0 && ${#FAILURES[@]} == 0 )); then
        echo "RESULT: PASS"
        exit 0
    fi
    echo "RESULT: FAIL"
    exit 1
}

mkdir -p "${REPO}/target"
# Taken before anything else, preflight cleanup included.
exec 7>>"${LOCK}"
flock -n 7 || { echo "${PROG}: another bluegreen-e2e run holds ${LOCK}; refusing." >&2; exit 1; }

rm -rf "${LOGS}"; mkdir -p "${LOGS}"
trap teardown EXIT
trap 'say "interrupted"; exit 1' INT TERM HUP

# ---------- 0. preflight ----------

step_begin preflight "tools, image, port; clearing any leftover of a previous run"
for tool in docker curl flock awk; do
    command -v "${tool}" >/dev/null 2>&1 || abort "${tool} is required"
done
docker compose version >/dev/null 2>&1 || abort "docker compose (v2) is required"
# BGE2E_IMAGE: test that image (bin/run-tests.sh --all passes the one it built from HEAD's WAR) instead of
# whatever wikantik:latest is. The scripts under test release wikantik:latest, so it is pointed at that image
# for the run and put back by the teardown, like the slot tags.
SRC_IMAGE="${BGE2E_IMAGE:-wikantik:latest}"
IMG="$(docker image inspect -f '{{.Id}}' "${SRC_IMAGE}" 2>/dev/null)" \
    || abort "there is no image ${SRC_IMAGE}; build it first: bin/container.sh build"
[[ "$(docker image inspect -f '{{index .Config.Labels "com.wikantik.ha.lease-supported"}}' "${IMG}" 2>/dev/null)" == true ]] \
    || abort "${SRC_IMAGE} has no com.wikantik.ha.lease-supported=true label (an image from before stage D); rebuild it: bin/container.sh build"
CLEANUP_IMG="${IMG}"
# The image is what the e2e tests: one built before the last commit does not carry it.
IMG_CREATED="$(docker image inspect -f '{{.Created}}' "${IMG}" 2>/dev/null)"
IMG_EPOCH="$(date -d "${IMG_CREATED}" +%s 2>/dev/null || echo 0)"
HEAD_EPOCH="$(git -C "${REPO}" log -1 --format=%ct 2>/dev/null || echo 0)"
say "${SRC_IMAGE} ${IMG:7:12} was built ${IMG_CREATED}"
if (( IMG_EPOCH < HEAD_EPOCH )); then
    say "WARN ${SRC_IMAGE} is older than HEAD's commit ($(date -d "@${HEAD_EPOCH}" -u +%Y-%m-%dT%H:%M:%SZ)): it may not contain the code under test; rebuild with bin/container.sh build"
fi
for t in "${TAGS[@]}"; do ORIG_TAG[${t}]="$(docker image inspect -f '{{.Id}}' "${t}" 2>/dev/null || true)"; done
STARTED=1
NEXT="$(docker image inspect -f '{{.Id}}' "${BGE2E_NEXT_IMAGE:-${IMG}}" 2>/dev/null)" || abort "there is no image ${BGE2E_NEXT_IMAGE}"
[[ "${NEXT}" == "${IMG}" ]] || say "the release step installs ${BGE2E_NEXT_IMAGE} ${NEXT:7:12}"
if [[ "${SRC_IMAGE}" != wikantik:latest ]]; then
    docker tag "${IMG}" wikantik:latest >/dev/null || abort "could not point wikantik:latest at ${SRC_IMAGE}"
    say "wikantik:latest points at ${SRC_IMAGE} for this run (put back by the teardown)"
fi
project_down
remove_work
if [[ -n "$(leftovers)" ]]; then abort "resources of ${PROJECT} are left from an earlier run and could not be removed"; fi
if (exec 3<>"/dev/tcp/127.0.0.1/${PORT}") 2>/dev/null; then
    abort "port ${PORT} is in use by something else; the e2e needs it"
fi
step_end "image ${IMG:7:12}"

# ---------- 1. the scratch project and the single topology ----------

step_begin single "scratch project; start db + wikantik (single); wait until it serves"
mkdir -p "${WORK}/compose" "${WORK}/docker/proxy" "${WORK}/pages" "${WORK}/backups" "${WORK}/textfile" \
    || abort "cannot create ${WORK}"
cp "${REPO}/docker-compose.yml" "${REPO}/docker-compose.prod.yml" "${REPO}/docker-compose.bluegreen.yml" \
    "${REPO}/bin/e2e/bluegreen-e2e.overlay.yml" "${WORK}/compose/" || abort "cannot copy the compose files"
if ! cp -r "${REPO}/docker/db" "${WORK}/docker/" || ! cp "${REPO}/docker/proxy/Caddyfile" "${WORK}/docker/proxy/"; then
    abort "cannot copy docker/db and the Caddyfile"
fi
cp "${REPO}/docs/wikantik-pages/Main.md" "${REPO}/docs/wikantik-pages/About.md" "${WORK}/pages/" \
    || abort "cannot seed the page folder"
cat > "${WORK}/docker-compose.yml" <<'EOF'
# bluegreen-e2e: the real compose files plus the e2e overlay, merged in this order (as -f would).
include:
  - path:
      - compose/docker-compose.yml
      - compose/docker-compose.prod.yml
      - compose/docker-compose.bluegreen.yml
      - compose/bluegreen-e2e.overlay.yml
    project_directory: .
EOF
printf '# bluegreen-e2e placeholder: merged through docker-compose.yml (include)\nservices: {}\n' > "${WORK}/docker-compose.prod.yml"
printf '# bluegreen-e2e placeholder: merged through docker-compose.yml (include)\nservices: {}\n' > "${WORK}/docker-compose.bluegreen.yml"
# .env from .env.example with a fresh database password (never printed) and the scratch paths.
PW="$(od -An -tx1 -N16 /dev/urandom | tr -d ' \n')"
[[ ${#PW} -eq 32 ]] || abort "could not generate a password"
( umask 077
  sed -e "s|^POSTGRES_PASSWORD=.*|POSTGRES_PASSWORD=${PW}|" \
      -e "s|^WIKANTIK_BASE_URL=.*|WIKANTIK_BASE_URL=${BASE}/|" \
      -e "s|^BACKUP_DIR=.*|BACKUP_DIR=${WORK}/backups|" \
      -e "s|^BACKUP_TEXTFILE_DIR=.*|BACKUP_TEXTFILE_DIR=${WORK}/textfile|" \
      "${REPO}/.env.example" > "${WORK}/.env"
  printf 'WIKANTIK_HOST_PORT=%s\nWIKANTIK_PAGES_DIR=%s\nWIKANTIK_GENAI_MODE=none\n' "${PORT}" "${WORK}/pages" >> "${WORK}/.env"
  printf 'JAVA_OPTS=-Dwikantik.ha.lease.seconds=%d -Dwikantik.ha.lease.renewSeconds=%d -Dwikantik.ha.lease.deadlineSeconds=%d\n' \
      "${E2E_LEASE_SECONDS}" $(( E2E_LEASE_SECONDS / 3 )) $(( E2E_LEASE_SECONDS * 2 / 3 )) >> "${WORK}/.env"
) || abort "cannot write ${WORK}/.env"
unset PW
dc config -q 2>"${LOGS}/compose-config.err" || abort "the scratch compose project does not resolve: $(head -3 "${LOGS}/compose-config.err")"
# Kept as evidence with the credentials redacted (the resolved model inlines the scratch DB password).
( umask 077; dc config 2>/dev/null | sed -E 's/^([[:space:]]*[A-Z_]*(PASSWORD|SECRET|TOKEN)[A-Z_]*:[[:space:]]*).*/\1<redacted>/' \
    > "${LOGS}/compose-resolved.yml" )
if awk '/^  db:/{f=1; next} /^  [^ ]/{f=0} f && /published/' "${LOGS}/compose-resolved.yml" | grep -q .; then
    abort "the overlay did not remove the db's published port"
fi
dc up -d db wikantik > "${LOGS}/single-up.log" 2>&1 || abort "could not start db + wikantik ($(tail -3 "${LOGS}/single-up.log"))"
wait_http 300 /api/health "${PAGE_PATH}" || abort "the single container did not serve ${PAGE_PATH} within 300s"
step_end "single serves ${PAGE_PATH}"

# ---------- 2. enable ----------

step_begin enable "bluegreen.sh enable"
run_bg enable
(( BG_RC == 0 )) || abort "bluegreen.sh enable exited ${BG_RC}"
[[ "$(tr -d '[:space:]' < "${WORK}/.topology" 2>/dev/null)" == bluegreen ]] || check_fail ".topology does not say bluegreen"
probe wikantik
[[ "${R_STATE}" == absent ]] || check_fail "the single wikantik container still exists (${R_STATE})"
probe proxy
[[ "${R_STATE}" == running ]] || check_fail "the proxy is not running (${R_STATE})"
wait_roles 60 wikantik-blue wikantik-green || abort "want blue active and green a healthy standby; saw ${SLOTS_DESC}"
wait_http 60 /api/health "${PAGE_PATH}" || check_fail "the proxy does not serve ${PAGE_PATH}"
step_end "blue active, green standby"

# ---------- 3. release ----------

step_begin release "bluegreen.sh release wikantik:e2e-next with reads through the proxy"
docker tag "${NEXT}" wikantik:e2e-next || abort "cannot tag wikantik:e2e-next"
reads_start release
sleep 1
REL_T0="$(now_ms)"
run_bg release wikantik:e2e-next
REL_S="$(( ( $(now_ms) - REL_T0 ) / 1000 ))"
sleep 2
reads_stop
REL_NOTE="${READS_FAILED}/${READS_TOTAL} reads failed, longest ${READS_MAX_S}s, release ${REL_S}s"
(( BG_RC == 0 )) || abort "bluegreen.sh release exited ${BG_RC}"
(( READS_FAILED == 0 )) || check_fail "${READS_FAILED} of ${READS_TOTAL} reads through the proxy were not 200 during release (must be 0); see ${LOGS}/reads-release.log"
wait_roles 60 wikantik-green wikantik-blue || abort "want green active and blue a healthy standby; saw ${SLOTS_DESC}"
[[ "$(docker inspect -f '{{.Config.Image}}' "$(cid_of wikantik-green)" 2>/dev/null)" == wikantik:green ]] \
    || check_fail "wikantik-green does not run the image wikantik:green"
[[ "$(docker image inspect -f '{{.Id}}' wikantik:green 2>/dev/null)" == "$(docker image inspect -f '{{.Id}}' wikantik:e2e-next 2>/dev/null)" ]] \
    || check_fail "wikantik:green is not wikantik:e2e-next"
step_end "${REL_NOTE}"

# ---------- 4. rollback ----------

step_begin rollback "bluegreen.sh rollback (reads counted, not asserted)"
reads_start rollback
sleep 1
run_bg rollback
sleep 2
reads_stop
RB_NOTE="${READS_FAILED}/${READS_TOTAL} reads failed (informational), longest ${READS_MAX_S}s"
(( BG_RC == 0 )) || abort "bluegreen.sh rollback exited ${BG_RC}"
wait_roles 60 wikantik-blue wikantik-green || abort "want blue active and green a healthy standby; saw ${SLOTS_DESC}"
step_end "${RB_NOTE}"

# ---------- 5. crash of the active slot ----------

step_begin crash "SIGKILL the active slot's JVM; the spare takes over within 90 s; the killed slot returns as the standby"
slots_now
VICTIM="${ACTIVE}"
[[ -n "${VICTIM}" ]] || abort "no active slot before the crash (${SLOTS_DESC})"
SURVIVOR="wikantik-blue"; [[ "${VICTIM}" == wikantik-blue ]] && SURVIVOR="wikantik-green"
VCID="$(cid_of "${VICTIM}")"
RESTARTS0="$(docker inspect -f '{{.RestartCount}}' "${VCID}")"
VPID="$(docker inspect -f '{{.State.Pid}}' "${VCID}")"
KILL_IMG="$(docker inspect -f '{{.Image}}' "$(cid_of proxy)" 2>/dev/null)"
# Fail closed: a full 64-hex container id (an empty one would match every cgroup line), a pid above 1 and the
# id of the slot's running container read back from that pid's own record; anything else kills nothing.
[[ "${VCID}" =~ ^[0-9a-f]{64}$ ]] || abort "${VICTIM}'s container id '${VCID}' is not a full container id; nothing was killed"
[[ "${VPID}" =~ ^[1-9][0-9]*$ && "${VPID}" != 1 && -n "${KILL_IMG}" ]] || abort "cannot find ${VICTIM}'s JVM pid or the proxy image"
[[ "$(docker inspect -f '{{.State.Running}} {{.State.Pid}}' "${VCID}" 2>/dev/null)" == "true ${VPID}" ]] \
    || abort "${VICTIM} is not running as pid ${VPID} any more; nothing was killed"
reads_start crash
CRASH_T0="$(now_ms)"
# The pid is checked to still belong to the victim's container (its cgroup names the container id) in the same
# short-lived container that kills it, so a pid reused meanwhile is never signalled.
# shellcheck disable=SC2016  # expanded by the sh in that container
docker run --rm --pid=host --network none --entrypoint sh "${KILL_IMG}" \
    -c 'case "$1" in *[!0-9a-f]*|"") exit 4 ;; esac; [ "${#1}" -eq 64 ] || exit 4
        case "$2" in *[!0-9]*|""|0|1) exit 4 ;; esac
        grep -qF "$1" "/proc/$2/cgroup" || exit 3; kill -9 "$2"' sh "${VCID}" "${VPID}" >/dev/null 2>&1
KILL_RC=$?
(( KILL_RC == 3 )) && abort "pid ${VPID} no longer belongs to ${VICTIM}'s container; nothing was killed"
(( KILL_RC == 4 )) && abort "the kill was refused: container id or pid not well formed; nothing was killed"
(( KILL_RC == 0 )) || abort "could not SIGKILL ${VICTIM}'s JVM (pid ${VPID}) from the host pid namespace (exit ${KILL_RC})"
say "killed ${VICTIM}'s JVM (host pid ${VPID})"
if wait_roles 90 "${SURVIVOR}" -; then
    TAKEOVER_S="$(( ( $(now_ms) - CRASH_T0 ) / 1000 ))"
    say "${SURVIVOR} is active ${TAKEOVER_S}s after the crash"
else
    reads_stop
    abort "${SURVIVOR} did not become active within 90s of the crash (${SLOTS_DESC})"
fi
if wait_roles 180 "${SURVIVOR}" "${VICTIM}"; then
    BACK_S="$(( ( $(now_ms) - CRASH_T0 ) / 1000 ))"
else
    BACK_S="-"
    check_fail "${VICTIM} did not come back as a healthy standby within 180s of the crash (${SLOTS_DESC})"
fi
RESTARTS1="$(docker inspect -f '{{.RestartCount}}' "$(cid_of "${VICTIM}")" 2>/dev/null || echo "?")"
if ! [[ "${RESTARTS1}" =~ ^[0-9]+$ ]] || (( RESTARTS1 <= RESTARTS0 )); then
    check_fail "Docker did not restart ${VICTIM} (RestartCount ${RESTARTS0} -> ${RESTARTS1})"
fi
sleep 2
reads_stop
step_end "takeover ${TAKEOVER_S}s, ${VICTIM} standby again at ${BACK_S}s; reads ${READS_FAILED}/${READS_TOTAL} failed (informational), longest ${READS_MAX_S}s"

# ---------- 6. both slots restarted at once ----------

step_begin reboot "docker restart both slots at once; exactly one active within 120 s, the other a standby"
BCID="$(cid_of wikantik-blue)"; GCID="$(cid_of wikantik-green)"
REBOOT_T0="$(now_ms)"
docker restart "${BCID}" > /dev/null 2>&1 & R1=$!
docker restart "${GCID}" > /dev/null 2>&1 & R2=$!
wait "${R1}" || check_fail "docker restart wikantik-blue failed"
wait "${R2}" || check_fail "docker restart wikantik-green failed"
say "both restarted after $(( ( $(now_ms) - REBOOT_T0 ) / 1000 ))s"
REMAIN=$(( 120 - ( $(now_ms) - REBOOT_T0 ) / 1000 ))
(( REMAIN < 1 )) && REMAIN=1
if wait_roles "${REMAIN}" any other; then
    REBOOT_S="$(( ( $(now_ms) - REBOOT_T0 ) / 1000 ))"
    say "${ACTIVE} active, ${STANDBY} standby, ${REBOOT_S}s after the restart"
else
    abort "within 120s of the restart: want exactly one active and the other a healthy standby; saw ${SLOTS_DESC}"
fi
step_end "${ACTIVE} active and ${STANDBY} standby at ${REBOOT_S}s"

# ---------- 7. host restart ----------

step_begin hostrestart "stop-all/start-all, then kill-all/start-all twice, no ordering; same active slot, standby, no hold, page served"

# lease_row — one line: holder|epoch|released|hold|holder_version|expires|last_unplanned_takeover ("-" when unreadable).
lease_row() {
    local cid out="" sql
    sql="SELECT coalesce(holder,''), epoch, released, hold, coalesce(holder_version,''), expires, coalesce(last_unplanned_takeover::text,'') FROM ha_lease WHERE name = 'active'"
    cid="$(cid_of db)"
    if [[ -n "${cid}" ]]; then
        # shellcheck disable=SC2016  # expanded inside the db container
        out="$(docker exec "${cid}" sh -c 'exec psql -X -q -t -A -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "$1"' psql "${sql}" 2>/dev/null </dev/null | head -1)"
    fi
    printf '%s' "${out:--}"
}
# project_cids — every container of this compose project (running or not), one id per line.
project_cids() { docker ps -a -q --no-trunc --filter "label=com.docker.compose.project=${PROJECT}"; }

# hr_wait LABEL TIMEOUT A B — start every exited project container again (a slot may exit when it boots before
# Postgres answers; the restart policy is checked and logged, a docker start does the rest), then poll until
# exactly A is active, B is a standby, the hold is false and the page is served through the proxy.
# Sets HR_S (seconds, or "-") and returns 1 on timeout.
hr_wait() {
    local label="$1" timeout="$2" want_a="$3" want_b="$4" t0 c st n row hold page last_start=0 now
    t0="$(now_ms)"
    while true; do
        now="$(now_ms)"
        if (( now - last_start >= 4000 )); then
            last_start="${now}"
            for c in $(project_cids); do
                st="$(docker inspect -f '{{.State.Status}}' "${c}" 2>/dev/null)" || continue
                if [[ "${st}" == exited || "${st}" == created ]]; then
                    n="$(docker inspect -f '{{index .Config.Labels "com.docker.compose.service"}} policy={{.HostConfig.RestartPolicy.Name}} exit={{.State.ExitCode}} restarts={{.RestartCount}}' "${c}" 2>/dev/null)"
                    say "${label}: ${n} is ${st}; docker start again ($(( ( now - t0 ) / 1000 ))s in)"
                    docker start "${c}" >/dev/null 2>&1 || say "${label}: docker start of ${c:0:12} failed"
                fi
            done
        fi
        slots_now
        if (( NREADY > 1 )) && (( ! TWO_WRITERS_SEEN )); then
            check_fail "${label}: two slots answered readiness 200 at once: ${SLOTS_DESC}"; TWO_WRITERS_SEEN=1
        fi
        if (( NREADY == 1 )) && [[ "${ACTIVE}" == "${want_a}" && "${STANDBY}" == "${want_b}" ]]; then
            row="$(lease_row)"; IFS='|' read -r _ _ _ hold _ <<<"${row}"
            page="$(http_code "${PAGE_PATH}")"
            if [[ "${hold}" == f && "${page}" == 200 ]]; then
                HR_S="$(( ( $(now_ms) - t0 ) / 1000 ))"; return 0
            fi
        fi
        if (( ( $(now_ms) - t0 ) / 1000 >= timeout )); then HR_S="-"; return 1; fi
        sleep 1
    done
}

hr_all() {  # hr_all VERB — docker VERB (stop|kill|start) on every project container at once
    local verb="$1" c pids=() p rc=0
    for c in $(project_cids); do docker "${verb}" "${c}" >/dev/null 2>&1 & pids+=($!); done
    for p in "${pids[@]}"; do wait "${p}" || rc=1; done
    return "${rc}"
}

slots_now
HR_A="${ACTIVE}"; HR_B="${STANDBY}"
[[ -n "${HR_A}" && -n "${HR_B}" ]] || abort "want an active slot and a standby before the host restart; saw ${SLOTS_DESC}"
HR_ROW0="$(lease_row)"; IFS='|' read -r _ _ _ _ HR_VER _ _ <<<"${HR_ROW0}"
say "before: active ${HR_A} (lease version '${HR_VER}'), standby ${HR_B}; lease ${HR_ROW0}"
[[ "${HR_VER}" == "e2e-${HR_A#wikantik-}" ]] \
    || check_fail "the lease row's holder_version is '${HR_VER}', not e2e-${HR_A#wikantik-}: the slots do not report different versions, so the boot preference is not exercised"
mapfile -t HR_ALL < <(project_cids)
docker inspect -f '{{index .Config.Labels "com.docker.compose.service"}}={{.HostConfig.RestartPolicy.Name}}' "${HR_ALL[@]}" 2>/dev/null \
    | tr '\n' ' ' | sed 's/^/    restart policies: /'; echo
HR_TIMES=()
HR_CYCLES=("stop:clean stop-all, start-all" "kill:hard kill-all, start-all" "kill:second hard kill-all, start-all at once")
HR_N=0
for HR_CYCLE in "${HR_CYCLES[@]}"; do
    HR_N=$(( HR_N + 1 )); HR_VERB="${HR_CYCLE%%:*}"; HR_LABEL="host restart ${HR_N} (${HR_CYCLE#*:})"
    HR_PRE="$(lease_row)"
    say "${HR_LABEL}: docker ${HR_VERB} on $(project_cids | wc -l | tr -d ' ') containers at once; lease before: ${HR_PRE}"
    hr_all "${HR_VERB}" || say "WARN docker ${HR_VERB} of some container failed"
    hr_all start || say "WARN docker start of some container failed (retried below)"
    if hr_wait "${HR_LABEL}" 180 "${HR_A}" "${HR_B}"; then
        HR_TIMES+=("${HR_S}s")
        HR_POST="$(lease_row)"
        say "${HR_LABEL}: ${HR_A} active, ${HR_B} standby, hold false, ${PAGE_PATH} served ${HR_S}s after docker start; lease ${HR_VERB} after: ${HR_POST}"
        if [[ "${HR_VERB}" == kill ]]; then
            # A takeover of a row last renewed before Postgres restarted never stamps the hold window (the crash step
            # above armed it): last_unplanned_takeover must come through a hard host restart unchanged.
            IFS='|' read -r _ _ _ _ _ _ HR_LUT0 <<<"${HR_PRE}"
            IFS='|' read -r _ _ _ _ _ _ HR_LUT1 <<<"${HR_POST}"
            if [[ "${HR_PRE}" == - || "${HR_POST}" == - || "${HR_LUT0}" != "${HR_LUT1}" ]]; then
                check_fail "${HR_LABEL}: last_unplanned_takeover was '${HR_LUT0}' before and is '${HR_LUT1}' after (lease before ${HR_PRE} after ${HR_POST}): a stack-restart takeover must not stamp the hold window"
            fi
        fi
    else
        HR_TIMES+=("FAIL")
        slots_now
        HR_POST="$(lease_row)"
        check_fail "${HR_LABEL}: within 180s want only ${HR_A} active, ${HR_B} standby, hold false and ${PAGE_PATH} 200; saw ${SLOTS_DESC}| lease (holder|epoch|released|hold|version|expires|last_unplanned_takeover) before ${HR_PRE} after ${HR_POST}; page $(http_code "${PAGE_PATH}")"
        echo "${HR_LABEL}: lease after: ${HR_POST}; slots: ${SLOTS_DESC}" >> "${LOGS}/hostrestart-evidence.log"
        # Leave a working stack for the steps after this one: clear the hold the way an operator would.
        run_bg clear-hold
        wait_roles 120 any other || say "WARN stack did not recover after clear-hold: ${SLOTS_DESC}"
        slots_now; HR_A="${ACTIVE:-${HR_A}}"; HR_B="${STANDBY:-${HR_B}}"
    fi
    echo "${HR_LABEL}: lease before ${HR_PRE}; after $(lease_row); ${HR_TIMES[-1]}" >> "${LOGS}/hostrestart-evidence.log"
done
step_end "timings clean=${HR_TIMES[0]} hard=${HR_TIMES[1]} second-hard=${HR_TIMES[2]} (active ${HR_A})"
SUMMARY_EXTRA="hostrestart timings: clean ${HR_TIMES[0]}, hard ${HR_TIMES[1]}, second hard ${HR_TIMES[2]}"

# ---------- 8. proxy headers ----------

step_begin proxy "CF-Connecting-IP and X-Forwarded-Proto through the proxy"
UA="bge2e-probe-$$-$(now_ms)"
HDRS="$(curl -s -o /dev/null -D - -m 40 -A "${UA}" -H "CF-Connecting-IP: ${CLIENT_IP}" -H 'X-Forwarded-Proto: https' "${BASE}/wiki/Main" 2>/dev/null | tr -d '\r')"
printf '%s\n' "${HDRS}" > "${LOGS}/proxy-https-headers.txt"
CTRL="$(curl -s -o /dev/null -D - -m 40 -A "${UA}-control" -H "CF-Connecting-IP: ${CLIENT_IP}" "${BASE}/wiki/Main" 2>/dev/null | tr -d '\r')"
printf '%s\n' "${CTRL}" > "${LOGS}/proxy-control-headers.txt"
[[ "${HDRS}" == "HTTP/1.1 200"* ]] || check_fail "GET /wiki/Main through the proxy did not answer 200: $(head -1 <<<"${HDRS}")"
# An anonymous page view holds no session (since 2.9.21), so the cookie comes from a path that still
# opens one: the attachment servlet, which answers 404 for a missing file and sets the session cookie.
COOKIE_PATH="/attach/Main/bge2e-none.png"
COOKIE="$(curl -s -o /dev/null -D - -m 40 -H "CF-Connecting-IP: ${CLIENT_IP}" -H 'X-Forwarded-Proto: https' "${BASE}${COOKIE_PATH}" 2>/dev/null | tr -d '\r' | grep -i '^set-cookie: JSESSIONID=' | head -1)"
CTRL_COOKIE="$(curl -s -o /dev/null -D - -m 40 -H "CF-Connecting-IP: ${CLIENT_IP}" "${BASE}${COOKIE_PATH}" 2>/dev/null | tr -d '\r' | grep -i '^set-cookie: JSESSIONID=' | head -1)"
SECURE_NOTE="cookie with XFP https: ${COOKIE:+${COOKIE#*; }}"
if [[ -z "${COOKIE}" ]]; then
    check_fail "no JSESSIONID cookie on GET ${COOKIE_PATH}; the secure observable is missing"
elif ! grep -qi '; *secure' <<<"${COOKIE}"; then
    check_fail "the JSESSIONID cookie is not Secure although X-Forwarded-Proto was https: ${COOKIE}"
fi
if [[ -n "${CTRL_COOKIE}" ]] && grep -qi '; *secure' <<<"${CTRL_COOKIE}"; then
    check_fail "the JSESSIONID cookie is Secure even without X-Forwarded-Proto (the check proves nothing): ${CTRL_COOKIE}"
fi
LOGLINE=""
deadline=$(( SECONDS + 30 ))
while [[ -z "${LOGLINE}" ]] && (( SECONDS < deadline )); do
    for s in wikantik-blue wikantik-green; do
        cid="$(cid_of "${s}")"; [[ -n "${cid}" ]] || continue
        LOGLINE="$(docker exec "${cid}" sh -c "grep -h -F '\"${UA}\"' /opt/wikantik/logs/access.*.log /usr/local/tomcat/logs/access.*.log 2>/dev/null" | head -1)"
        [[ -n "${LOGLINE}" ]] && break
    done
    [[ -n "${LOGLINE}" ]] || sleep 1
done
printf '%s\n' "${LOGLINE}" > "${LOGS}/proxy-access-log-line.txt"
LOGGED_CLIENT="${LOGLINE%% *}"
if [[ -z "${LOGLINE}" ]]; then
    check_fail "the request (User-Agent ${UA}) is not in either slot's Tomcat access log after 30s"
elif [[ "${LOGGED_CLIENT}" != "${CLIENT_IP}" ]]; then
    check_fail "Tomcat's access log shows client ${LOGGED_CLIENT}, not ${CLIENT_IP}: ${LOGLINE}"
fi
step_end "access log client ${LOGGED_CLIENT:-none}; ${SECURE_NOTE}"

# ---------- 9. disable ----------

step_begin disable "bluegreen.sh disable; the single container serves; no proxy or slot container is left"
run_bg disable
(( BG_RC == 0 )) || abort "bluegreen.sh disable exited ${BG_RC}"
[[ ! -e "${WORK}/.topology" ]] || check_fail ".topology still exists"
for s in proxy wikantik-blue wikantik-green; do
    probe "${s}"
    [[ "${R_STATE}" == absent ]] || check_fail "a ${s} container is left (${R_STATE})"
done
probe wikantik
[[ "${R_STATE}" == running ]] || check_fail "the single wikantik container is not running (${R_STATE})"
wait_http 120 /api/health "${PAGE_PATH}" || check_fail "the single container does not serve ${PAGE_PATH} on port ${PORT}"
step_end "single serves; no proxy or slot container"

exit 0
