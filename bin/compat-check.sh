#!/usr/bin/env bash
#
# compat-check.sh — does the previous release still work on what this build leaves behind?
#
# During a release (and a rollback) two app versions meet one database and one page
# folder. This script proves that before the tag is cut:
#
#   1. Start a fresh pgvector container and a page volume seeded with three pages
#      (Main, one that says "wiki", one with a wikilink).
#   2. Build the NEW code into the image wikantik:compat-new-<run suffix> (docker build of
#      this checkout, several minutes) and start it on them. Through REST, as the seeded
#      admin: change the forced password, create and edit a page, upload an attachment,
#      post a comment, sign in. Then run bin/smoke-wiki.sh.
#   3. Stop it. Start the PREVIOUS image, ghcr.io/jakefearsd/wikantik:X.Y.Z, on the same
#      database and pages with a fresh work folder, started the way a deployed old
#      container is (no variable it might not know).
#   4. Smoke it, sign in, read back the page text, the attachment bytes and the comment
#      body, and make one more edit.
#   5. Fail on any failed step, or on any ERROR line in the previous version's log that
#      bin/compat-check.allow does not accept.
#
# The previous image is pulled on every run; if it cannot be pulled the check FAILS
# (exit 2) even when a local copy exists, so a release cannot pass by skipping it.
# Embeddings are off (WIKANTIK_GENAI_MODE=none), so no embedder is contacted. Passwords
# are made fresh in each run, never printed, and live only in the throwaway database.
#
# Needs Docker and the network (ghcr.io; the pgvector image of docker-compose.yml if it is
# not local). It is slow, so it runs only in `bin/run-tests.sh --all`.
#
# Usage: bin/compat-check.sh [--from X.Y.Z] [--keep]
#   --from X.Y.Z   previous version (default: the highest vX.Y.Z git tag that does not
#                  point at HEAD). Use it when production runs something older than that.
#   --keep         keep containers, volumes, network and logs for inspection; the names
#                  and the removal commands are printed. Without it, an EXIT/INT/TERM trap
#                  removes exactly the names this run created (every name ends in a
#                  run-unique suffix; nothing else on the machine is touched).
#   --help, -h     this text
#
# bin/compat-check.allow: ERROR lines of the previous version that are accepted. One
# extended regular expression per line, each preceded by a comment saying why; `#` lines
# and blank lines are ignored. An ERROR line (ECS JSON "log.level":"ERROR", an entrypoint
# "ERROR:" line, or a Tomcat SEVERE line) that matches none of them fails the check.
#
# What a run leaves behind: nothing, except the pulled previous image, the base images the build
# pulls if they were missing (maven, tomcat) and, once, the pgvector image if it was not local.
# The build is done in two steps, the build stage as wikantik:compat-build-<run suffix> and the
# final image as wikantik:compat-new-<run suffix>; the trap removes both tags, which drops their
# layers, and every build container. A failed or interrupted build is cleaned from its own
# log: the ids of the layers it created (never a cached layer, never a tagged image, never with -f)
# are removed in reverse order. No layer cache is kept, so every run builds from scratch (about
# 5 minutes). With --keep both tags are kept and printed. With BuildKit there are no such layers.
#
# COMPAT_NEW_IMAGE=<local image>: use that image as the new build instead of building this checkout (the
# caller vouches it is this checkout; bin/run-tests.sh --all passes the image it built from its own WAR).
#
# Environment (tests and slow machines): COMPAT_HEALTH_TIMEOUT seconds to wait for an
# app to report UP (default 420); COMPAT_POLL_INTERVAL seconds between polls (default 3);
# COMPAT_PULL_TIMEOUT (default 900) and COMPAT_BUILD_TIMEOUT (default 3600) seconds for
# docker pull and docker build, which are cut off with exit 2.
#
# Exit codes: 0 compatible · 1 incompatible (a failed step or read-back, a previous
# version that does not start, a disallowed ERROR) · 2 could not run (no tag, image
# not pulled, Docker missing, image build failed, the new build did not start, the
# previous version's log could not be read).
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ALLOW="${ROOT}/bin/compat-check.allow"
GHCR="ghcr.io/jakefearsd/wikantik"
HEALTH_TIMEOUT="${COMPAT_HEALTH_TIMEOUT:-420}"
POLL="${COMPAT_POLL_INTERVAL:-3}"
PULL_TIMEOUT="${COMPAT_PULL_TIMEOUT:-900}"
BUILD_TIMEOUT="${COMPAT_BUILD_TIMEOUT:-3600}"
# bounded SECONDS COMMAND...: run COMMAND in the background and wait for it, so a signal sent to this
# script (Ctrl-C, kill) is handled at once and the trap can stop the command; a watchdog ends it
# after SECONDS (exit status 143, a failure). The command's redirections are those of the call.
CHILD_PID=""
bounded() {
    local t="$1" rc wd; shift
    "$@" &
    CHILD_PID=$!
    ( local i; for (( i = 0; i < t; i++ )); do sleep 1; kill -0 "${CHILD_PID}" 2>/dev/null || exit 0; done
      kill -TERM "${CHILD_PID}" 2>/dev/null ) &
    wd=$!
    wait "${CHILD_PID}"; rc=$?
    kill "${wd}" 2>/dev/null; wait "${wd}" 2>/dev/null
    CHILD_PID=""
    return "${rc}"
}

FROM=""
KEEP=0

usage() { awk '/^#!/{next} !/^#/{exit} {sub(/^# ?/,""); print}' "$0"; }
say()  { echo "compat-check: $*"; }
die_incompatible() { echo "INCOMPATIBLE: $*" >&2; exit 1; }
cannot_run()       { echo "COULD NOT RUN: $*" >&2; exit 2; }

while [[ $# -gt 0 ]]; do
    case "$1" in
        -h|--help) usage; exit 0 ;;
        --from)    [[ $# -ge 2 ]] || { echo "--from needs X.Y.Z" >&2; exit 2; }; FROM="$2"; shift 2 ;;
        --keep)    KEEP=1; shift ;;
        *)         echo "unknown argument: $1 (try --help)" >&2; exit 2 ;;
    esac
done

if [[ -z "${FROM}" ]]; then
    # A tag on HEAD is this build itself, not a previous version.
    HEAD_TAGS="$(git -C "${ROOT}" tag --points-at HEAD 2>/dev/null)"
    FROM="$(git -C "${ROOT}" tag -l 'v[0-9]*.[0-9]*.[0-9]*' 2>/dev/null \
            | grep -vxF -e "${HEAD_TAGS:-none}" | grep -E '^v[0-9]+\.[0-9]+\.[0-9]+$' | sed 's/^v//' | sort -V | tail -1)"
    [[ -n "${FROM}" ]] || cannot_run "no vX.Y.Z tag besides HEAD's own in this repository and no --from; nothing to compare with"
fi
[[ "${FROM}" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "--from must look like X.Y.Z, got '${FROM}'" >&2; exit 2; }
OLD_IMAGE="${GHCR}:${FROM}"

# ---- the allow file is checked before anything runs: a broken entry must not pass the gate ----
validate_allow() {
    local line n=0 prev="" rc
    [[ -f "${ALLOW}" ]] || return 0
    while IFS= read -r line || [[ -n "${line}" ]]; do
        n=$(( n + 1 ))
        if [[ "${line}" =~ ^[[:space:]]*(#|$) ]]; then prev="${line}"; continue; fi
        if ! [[ "${prev}" =~ ^[[:space:]]*# ]]; then
            echo "bin/compat-check.allow line ${n}: '${line}' is not preceded by a comment saying why" >&2; exit 2
        fi
        printf 'x\n' | grep -Eq -e "${line}" >/dev/null 2>&1; rc=$?
        if [[ "${rc}" == 2 ]]; then
            echo "bin/compat-check.allow line ${n}: '${line}' is not a valid extended regular expression" >&2; exit 2
        fi
        if printf '\n' | grep -Eq -e "${line}" >/dev/null 2>&1; then
            echo "bin/compat-check.allow line ${n}: '${line}' matches the empty string, so it would accept every line" >&2; exit 2
        fi
        prev="${line}"
    done < "${ALLOW}"
}
validate_allow

# ---- what this run creates (all names carry one run-unique suffix) ----------------------
SFX="$(printf '%05x%04x' "$$" "${RANDOM}")"
NET="wikantik-compat-net-${SFX}"
DB="wikantik-compat-db-${SFX}"
NEW="wikantik-compat-new-${SFX}"
OLD="wikantik-compat-old-${SFX}"
SEEDER="wikantik-compat-seed-${SFX}"
# COMPAT_NEW_IMAGE: an image of this checkout built by the caller (bin/run-tests.sh --all builds one from the
# WAR its unit phase installed). Used as the new build as it is: not built here and never removed.
NEW_IMAGE="${COMPAT_NEW_IMAGE:-wikantik:compat-new-${SFX}}"
BUILD_IMAGE="wikantik:compat-build-${SFX}"
V_PG="wikantik-compat-pgdata-${SFX}"
V_PAGES="wikantik-compat-pages-${SFX}"
V_WORK_NEW="wikantik-compat-work-new-${SFX}"
V_WORK_OLD="wikantik-compat-work-old-${SFX}"
CONTAINERS=(); VOLUMES=(); NETWORKS=(); IMAGES=()
WORK="$(mktemp -d)"

untrack_container() {
    local keep=() c
    for c in "${CONTAINERS[@]:-}"; do [[ -n "${c}" && "${c}" != "$1" ]] && keep+=("${c}"); done
    CONTAINERS=("${keep[@]:-}")
}

# cleanup_build_leftovers: the legacy builder logs " ---> <id>" for every step. Remove the build
# containers ("Running in") and, in reverse order, the untagged layers THIS run's logs show as
# newly created (not "Using cache", not the FROM base). Refusals (a child or a tag exists) are fine.
cleanup_build_leftovers() {
    local log id kind img ok x
    local -a ids=() cids=() seen=()
    for log in "${WORK}/build-stage.log" "${WORK}/build.log"; do
        [[ -f "${log}" ]] || continue
        # Only whole ids count: 12 or 64 hex digits, alone at the end of the line. "I" = a layer this
        # step created; "S" = any id printed (cached, FROM or new), the images a build container may run on.
        while read -r kind id; do
            case "${kind}" in C) cids+=("${id}") ;; I) ids+=("${id}"); seen+=("${id}") ;; S) seen+=("${id}") ;; esac
        done < <(awk '
            function whole(x) { return x ~ /^[0-9a-f]+$/ && (length(x) == 12 || length(x) == 64) }
            /^Step [0-9]+\/[0-9]+ : / { isfrom = ($0 ~ /^Step [0-9]+\/[0-9]+ : FROM /); cached = 0; next }
            /^ ---> Using cache$/ { cached = 1; next }
            /^ ---> Running in / { if (whole($4) && NF == 4) print "C", $4; next }
            /^ ---> / { if (NF == 2 && whole($2)) { print (!cached && !isfrom) ? "I" : "S", $2; cached = 0; isfrom = 0 } }
        ' "${log}")
    done
    # A build container is removed only if it runs on an image this run's log printed.
    for id in "${cids[@]:-}"; do
        [[ -n "${id}" ]] || continue
        img="$(docker inspect -f '{{.Image}}' "${id}" 2>/dev/null)"; img="${img#sha256:}"
        ok=0
        for x in "${seen[@]:-}"; do [[ -n "${x}" && "${img}" == "${x}"* ]] && { ok=1; break; }; done
        [[ "${ok}" == 1 ]] && { docker rm -f -v "${id}" >/dev/null 2>&1 || true; }
    done
    local i
    for (( i = ${#ids[@]} - 1; i >= 0; i-- )); do
        id="${ids[i]}"
        [[ -n "${id}" ]] || continue
        [[ "$(docker image inspect -f '{{len .RepoTags}}' "${id}" 2>/dev/null)" == "0" ]] || continue
        docker rmi "${id}" >/dev/null 2>&1 || true
    done
}

on_exit() {
    local rc=$?
    trap - EXIT INT TERM HUP
    if [[ -n "${CHILD_PID}" ]]; then   # a pull, build or exec still running: stop it first
        kill -TERM "${CHILD_PID}" 2>/dev/null; wait "${CHILD_PID}" 2>/dev/null
    fi
    if [[ "${KEEP}" == 1 ]]; then
        say "kept (--keep) until you remove it or bin/docker-cleanup.sh --apply runs (every bin/run-tests.sh does). Logs and files: ${WORK}"
        local c v n
        for c in "${CONTAINERS[@]:-}"; do [[ -n "${c}" ]] && say "container ${c}"; done
        for v in "${VOLUMES[@]:-}";    do [[ -n "${v}" ]] && say "volume ${v}"; done
        for n in "${NETWORKS[@]:-}";   do [[ -n "${n}" ]] && say "network ${n}"; done
        for n in "${IMAGES[@]:-}";     do [[ -n "${n}" ]] && say "image ${n}"; done
        say "remove with:"
        [[ ${#CONTAINERS[@]} -gt 0 && -n "${CONTAINERS[0]:-}" ]] && say "  docker rm -f -v ${CONTAINERS[*]}"
        [[ ${#VOLUMES[@]} -gt 0 && -n "${VOLUMES[0]:-}" ]] && say "  docker volume rm ${VOLUMES[*]}"
        [[ ${#NETWORKS[@]} -gt 0 && -n "${NETWORKS[0]:-}" ]] && say "  docker network rm ${NETWORKS[*]}"
        [[ ${#IMAGES[@]} -gt 0 && -n "${IMAGES[0]:-}" ]] && say "  docker rmi ${IMAGES[*]}"
        rm -f "${WORK}/app.env" "${WORK}/db.env"
        cleanup_build_leftovers
    else
        local c v n
        for c in "${CONTAINERS[@]:-}"; do [[ -n "${c}" ]] && { docker rm -f -v "${c}" >/dev/null 2>&1 || true; }; done
        for n in "${IMAGES[@]:-}";     do [[ -n "${n}" ]] && { docker rmi "${n}" >/dev/null 2>&1 || true; }; done
        cleanup_build_leftovers
        for v in "${VOLUMES[@]:-}";    do [[ -n "${v}" ]] && { docker volume rm "${v}" >/dev/null 2>&1 || true; }; done
        for n in "${NETWORKS[@]:-}";   do [[ -n "${n}" ]] && { docker network rm "${n}" >/dev/null 2>&1 || true; }; done
        rm -rf "${WORK}"
    fi
    exit "${rc}"
}
trap on_exit EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
trap 'exit 129' HUP

# ---- helpers -------------------------------------------------------------------------------
# A secret that needs no shell quoting and meets the password rules (upper, lower, digit, symbol).
secret() { local s; s="$( { head -c 96 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | head -c 20; } 2>/dev/null || true )"; echo "Cc1-${s}"; }

CJAR="${WORK}/jar"; : > "${CJAR}"
RESP="${WORK}/resp"
HTTP=""
# api METHOD URL [JSON]: JSON goes in on stdin (never on a command line). Sets HTTP, body in ${RESP}.
api() {
    local method="$1" url="$2" json="${3:-}"
    if [[ -n "${json}" ]]; then
        HTTP="$(printf '%s' "${json}" | curl -sS --max-time 60 -o "${RESP}" -w '%{http_code}' -X "${method}" \
                -H 'Content-Type: application/json' -H 'Accept: application/json' -b "${CJAR}" -c "${CJAR}" -d @- "${url}" 2>"${WORK}/curl.err")"
    else
        HTTP="$(curl -sS --max-time 60 -o "${RESP}" -w '%{http_code}' -X "${method}" \
                -H 'Accept: application/json' -b "${CJAR}" -c "${CJAR}" "${url}" 2>"${WORK}/curl.err")"
    fi
    [[ "${HTTP}" =~ ^2[0-9][0-9]$ ]]
}
# expect_ok WHAT: report a failed api() call and stop (INCOMPATIBLE: a step failed).
CUR="the new build"
expect_ok() {
    local what="$1"
    if ! [[ "${HTTP}" =~ ^2[0-9][0-9]$ ]]; then
        echo "response (HTTP ${HTTP:-none}): $(head -c 400 "${RESP}" 2>/dev/null) $(head -c 200 "${WORK}/curl.err" 2>/dev/null)" >&2
        die_incompatible "${what} failed on ${CUR}"
    fi
    say "  ${what}: OK"
}

port_of() {   # port_of CONTAINER -> host port Docker chose for 8080
    docker port "$1" 8080/tcp 2>/dev/null | head -1 | sed -E 's/.*:([0-9]+)$/\1/'
}

# wait_up CONTAINER : poll /api/health on the host port Docker published. Returns 0 up (and sets
# BASE to its URL), 1 container stopped, 2 timed out.
wait_up() {
    local c="$1" deadline=$(( SECONDS + HEALTH_TIMEOUT )) port body
    while (( SECONDS < deadline )); do
        if [[ "$(docker inspect -f '{{.State.Running}}' "${c}" 2>/dev/null)" != "true" ]]; then return 1; fi
        port="$(port_of "${c}")"
        if [[ -n "${port}" ]]; then
            body="$(curl -fsS --max-time 5 "http://127.0.0.1:${port}/api/health" 2>/dev/null || true)"
            if grep -qE '"status"[[:space:]]*:[[:space:]]*"UP"' <<<"${body}"; then
                BASE="http://127.0.0.1:${port}"
                return 0
            fi
        fi
        sleep "${POLL}"
    done
    return 2
}
# wait_search: the Lucene index is built in the background after start; /api/search is empty until
# it has the seeded pages. Wait for the first hit (the smoke script then judges search itself).
wait_search() {
    local deadline=$(( SECONDS + HEALTH_TIMEOUT ))
    while (( SECONDS < deadline )); do
        curl -fsS --max-time 5 "${BASE}/api/search?q=wiki" 2>/dev/null | grep -q '"name"' && return 0
        sleep "${POLL}"
    done
    return 1
}
show_log() { echo "---- last log lines of $1 ----" >&2; docker logs --tail 40 "$1" 2>&1 | tail -40 >&2; echo "----" >&2; }

# ---- 0. prerequisites ------------------------------------------------------------------------
command -v docker >/dev/null 2>&1 || cannot_run "docker is not installed"
docker info >/dev/null 2>&1 || cannot_run "the Docker daemon is not reachable"
command -v curl >/dev/null 2>&1 || cannot_run "curl is not installed"

PG_IMAGE="$(sed -nE 's/^[[:space:]]*image:[[:space:]]*(pgvector\/[^[:space:]]+).*/\1/p' "${ROOT}/docker-compose.yml" | head -1)"
[[ -n "${PG_IMAGE}" ]] || cannot_run "no pgvector image found in docker-compose.yml"

say "previous version ${FROM} (${OLD_IMAGE}); new build ${NEW_IMAGE}; run ${SFX}"
say "pulling ${OLD_IMAGE}"
bounded "${PULL_TIMEOUT}" docker pull "${OLD_IMAGE}" >"${WORK}/pull.log" 2>&1 \
    || { tail -5 "${WORK}/pull.log" >&2; cannot_run "cannot pull ${OLD_IMAGE}; a release must not pass by skipping this check"; }
if ! docker image inspect "${PG_IMAGE}" >/dev/null 2>&1; then
    say "pulling ${PG_IMAGE}"
    bounded "${PULL_TIMEOUT}" docker pull "${PG_IMAGE}" >"${WORK}/pull-pg.log" 2>&1 \
        || { tail -5 "${WORK}/pull-pg.log" >&2; cannot_run "cannot pull ${PG_IMAGE}"; }
fi

if [[ -n "${COMPAT_NEW_IMAGE:-}" ]]; then
    docker image inspect "${NEW_IMAGE}" >/dev/null 2>&1 || cannot_run "COMPAT_NEW_IMAGE ${NEW_IMAGE} is not a local image"
    say "using ${NEW_IMAGE} as the new build (COMPAT_NEW_IMAGE; not built here, not removed)"
else
    say "building ${NEW_IMAGE} from ${ROOT} (this takes several minutes)"
    bounded "${BUILD_TIMEOUT}" docker build --rm --force-rm --target build -t "${BUILD_IMAGE}" "${ROOT}" >"${WORK}/build-stage.log" 2>&1 \
        || { tail -30 "${WORK}/build-stage.log" >&2; cannot_run "the build stage failed or timed out (log: ${WORK}/build-stage.log)"; }
    IMAGES+=("${BUILD_IMAGE}")
    bounded "${BUILD_TIMEOUT}" docker build --rm --force-rm -t "${NEW_IMAGE}" "${ROOT}" >"${WORK}/build.log" 2>&1 \
        || { tail -30 "${WORK}/build.log" >&2; cannot_run "the image build failed or timed out (log: ${WORK}/build.log)"; }
    IMAGES+=("${NEW_IMAGE}")
fi

# ---- 1. database, pages -----------------------------------------------------------------------
DBPW="$(secret)"
ADMINPW="$(secret)"
umask 077
cat > "${WORK}/db.env" <<EOF
POSTGRES_DB=wikantik
POSTGRES_USER=wikantik
POSTGRES_PASSWORD=${DBPW}
EOF
# Embeddings off: WIKANTIK_GENAI_MODE=none forces every model-backed operation off, so nothing
# contacts an embedder. The previous image already reads this variable. No other tuning is set.
cat > "${WORK}/app.env" <<EOF
POSTGRES_HOST=${DB}
POSTGRES_PORT=5432
POSTGRES_DB=wikantik
POSTGRES_USER=wikantik
POSTGRES_PASSWORD=${DBPW}
WIKANTIK_BASE_URL=http://localhost:8080/
WIKANTIK_SEED_DEV_USERS=true
WIKANTIK_GENAI_MODE=none
EOF
umask 022

docker network create "${NET}" >/dev/null || cannot_run "cannot create the Docker network"; NETWORKS+=("${NET}")
for v in "${V_PG}" "${V_PAGES}" "${V_WORK_NEW}" "${V_WORK_OLD}"; do
    docker volume create "${v}" >/dev/null || cannot_run "cannot create volume ${v}"; VOLUMES+=("${v}")
done

say "starting the database"
CONTAINERS+=("${DB}")   # tracked first: a run that creates the container and then fails must still be cleaned up
docker run -d --name "${DB}" --network "${NET}" --env-file "${WORK}/db.env" \
    -v "${V_PG}:/var/lib/postgresql" -v "${ROOT}/docker/db:/docker-entrypoint-initdb.d:ro" \
    "${PG_IMAGE}" >/dev/null || cannot_run "cannot start the database container"
deadline=$(( SECONDS + 120 )); ready=0
while (( SECONDS < deadline )); do
    # TCP, not the socket: during first-start init the server listens on the socket only.
    if bounded 10 docker exec "${DB}" pg_isready -h 127.0.0.1 -U wikantik -d wikantik >/dev/null 2>&1; then ready=1; break; fi
    sleep 1
done
[[ "${ready}" == 1 ]] || { show_log "${DB}"; cannot_run "the database did not become ready"; }

# Three seeded pages: Main (the smoke script needs it), one that says "wiki", one with a wikilink.
mkdir -p "${WORK}/pages"
seed_page() {   # seed_page NAME NUMBER BODY
    printf -- '---\ncanonical_id: 01KC0MPAT0%016d\nsummary: Seeded by compat-check\n---\n%s\n' "$2" "$3" > "${WORK}/pages/$1.md"
}
seed_page Main 1 "# Main"$'\n\n'"Front page of the compatibility check wiki. See [[WikiOverview]] and [[LinkedPage]]."
seed_page WikiOverview 2 "# Wiki overview"$'\n\n'"A wiki is a set of pages that people edit together."
seed_page LinkedPage 3 "# Linked page"$'\n\n'"This page links back to [[Main]] and to [[WikiOverview]]."
# The helper is made from the pgvector image, not the app image: a new named volume is filled from
# the image it is first mounted in, and the app image ships about 1,200 pages that would join ours.
CONTAINERS+=("${SEEDER}")
docker create --name "${SEEDER}" -v "${V_PAGES}:/var/wikantik/pages" "${PG_IMAGE}" >/dev/null \
    || cannot_run "cannot create the page-seeding container"
docker cp "${WORK}/pages/." "${SEEDER}:/var/wikantik/pages/" >/dev/null \
    || cannot_run "cannot copy the seed pages into the page volume"
docker rm -f -v "${SEEDER}" >/dev/null 2>&1 || true
untrack_container "${SEEDER}"

# ---- 2. the new build ------------------------------------------------------------------------
say "starting the new build"
CONTAINERS+=("${NEW}")
docker run -d --name "${NEW}" --network "${NET}" --env-file "${WORK}/app.env" -p 127.0.0.1::8080 \
    -v "${V_PAGES}:/var/wikantik/pages" -v "${V_WORK_NEW}:/var/wikantik/work" \
    "${NEW_IMAGE}" >/dev/null || cannot_run "cannot start the new build"
BASE=""
wait_up "${NEW}"; up_rc=$?
if [[ "${up_rc}" != 0 ]]; then
    show_log "${NEW}"
    cannot_run "the new build did not come up ($([[ ${up_rc} == 1 ]] && echo 'the container stopped' || echo "no UP within ${HEALTH_TIMEOUT}s")); nothing was written"
fi
say "new build is up at ${BASE}"

TOKEN="${SFX}"
PAGE_V1="Compat note, first version. Token CT-${TOKEN}-one."
PAGE_V2="Compat note, edited by the new build. Token CT-${TOKEN}-two."
PAGE_V3="Compat note, edited by the previous version. Token CT-${TOKEN}-three."
COMMENT="Comment by the new build. Token CC-${TOKEN}."
head -c 4096 /dev/urandom > "${WORK}/compat.bin"

say "writing through REST as the seeded admin"
api POST "${BASE}/api/auth/login" "{\"username\":\"admin\",\"password\":\"admin123\"}"
expect_ok "first sign-in (seeded admin)"
api PUT "${BASE}/api/auth/profile" "{\"currentPassword\":\"admin123\",\"newPassword\":\"${ADMINPW}\"}"
expect_ok "forced password change"
: > "${CJAR}"
api POST "${BASE}/api/auth/login" "{\"username\":\"admin\",\"password\":\"${ADMINPW}\"}"
expect_ok "sign-in with the new password"
api PUT "${BASE}/api/pages/CompatNote" "{\"content\":\"${PAGE_V1}\",\"changeNote\":\"compat-check create\"}"
expect_ok "create page CompatNote"
api PUT "${BASE}/api/pages/CompatNote" "{\"content\":\"${PAGE_V2}\",\"changeNote\":\"compat-check edit\"}"
expect_ok "edit page CompatNote"
HTTP="$(curl -sS --max-time 60 -o "${RESP}" -w '%{http_code}' -X POST -b "${CJAR}" -c "${CJAR}" \
        -F "file=@${WORK}/compat.bin;filename=compat.bin" -F "name=compat.bin" "${BASE}/api/attachments/CompatNote" 2>"${WORK}/curl.err")"
expect_ok "upload attachment compat.bin"
api POST "${BASE}/api/comment-threads?page=CompatNote" "{\"exact\":\"Compat note\",\"text\":\"${COMMENT}\"}"
expect_ok "post a comment"
: > "${CJAR}"
api POST "${BASE}/api/auth/login" "{\"username\":\"admin\",\"password\":\"${ADMINPW}\"}"
expect_ok "sign in again on a fresh session"

say "smoke on the new build"
wait_search || say "  (search returned nothing within ${HEALTH_TIMEOUT}s; the smoke will say so)"
bash "${ROOT}/bin/smoke-wiki.sh" "${BASE}" >"${WORK}/smoke-new.log" 2>&1 \
    || { cat "${WORK}/smoke-new.log" >&2; die_incompatible "smoke failed on the new build"; }
say "  smoke: OK"

say "stopping the new build"
docker stop -t 90 "${NEW}" >/dev/null 2>&1 || true
[[ "$(docker inspect -f '{{.State.Running}}' "${NEW}" 2>/dev/null)" == "false" ]] \
    || cannot_run "the new build is still running after docker stop; not starting the previous version on a database in use"
docker logs "${NEW}" >"${WORK}/new.log" 2>&1 || true

# ---- 3. the previous version on the same database and pages -----------------------------------------
CUR="previous version ${FROM}"
say "starting the previous version ${FROM} on the same database and pages (fresh work folder)"
CONTAINERS+=("${OLD}")
docker run -d --name "${OLD}" --network "${NET}" --env-file "${WORK}/app.env" -p 127.0.0.1::8080 \
    -v "${V_PAGES}:/var/wikantik/pages" -v "${V_WORK_OLD}:/var/wikantik/work" \
    "${OLD_IMAGE}" >/dev/null || cannot_run "cannot start the previous image"
wait_up "${OLD}"; up_rc=$?
if [[ "${up_rc}" != 0 ]]; then
    show_log "${OLD}"
    docker logs "${OLD}" >"${WORK}/old.log" 2>&1 || true
    die_incompatible "the previous version ${FROM} does not start on what the new build left ($([[ ${up_rc} == 1 ]] && echo 'the container stopped' || echo "no UP within ${HEALTH_TIMEOUT}s"))"
fi
say "previous version is up at ${BASE}"

say "smoke on the previous version"
wait_search || say "  (search returned nothing within ${HEALTH_TIMEOUT}s; the smoke will say so)"
bash "${ROOT}/bin/smoke-wiki.sh" "${BASE}" >"${WORK}/smoke-old.log" 2>&1 \
    || { cat "${WORK}/smoke-old.log" >&2; die_incompatible "smoke failed on the previous version"; }
say "  smoke: OK"

say "reading back what the new build wrote"
: > "${CJAR}"
api POST "${BASE}/api/auth/login" "{\"username\":\"admin\",\"password\":\"${ADMINPW}\"}"
expect_ok "sign-in (password set by the new build)"

page="$(curl -fsS --max-time 30 -b "${CJAR}" "${BASE}/wiki/CompatNote?format=md" 2>/dev/null || true)"
[[ "${page}" == *"${PAGE_V2}"* ]] || die_incompatible "read-back of the page text failed: CompatNote does not hold what the new build saved (previous version ${FROM} cannot read it)"
say "  page text: OK"

rm -f "${WORK}/compat.back"
HTTP="$(curl -sS --max-time 30 -o "${WORK}/compat.back" -w '%{http_code}' -b "${CJAR}" "${BASE}/api/attachments/CompatNote/compat.bin" 2>/dev/null || true)"
{ [[ "${HTTP}" =~ ^2 ]] && cmp -s "${WORK}/compat.bin" "${WORK}/compat.back"; } \
    || die_incompatible "read-back of the attachment failed (HTTP ${HTTP}): compat.bin differs from the bytes uploaded (previous version ${FROM})"
say "  attachment bytes: OK"

api GET "${BASE}/api/comment-threads?page=CompatNote"
{ [[ "${HTTP}" =~ ^2 ]] && grep -qF "${COMMENT}" "${RESP}"; } \
    || die_incompatible "read-back of the comment failed (HTTP ${HTTP}): its body is not returned (previous version ${FROM})"
say "  comment body: OK"

say "one more edit with the previous version"
api PUT "${BASE}/api/pages/CompatNote" "{\"content\":\"${PAGE_V3}\",\"changeNote\":\"compat-check edit by previous version\"}"
expect_ok "edit page CompatNote"
page="$(curl -fsS --max-time 30 -b "${CJAR}" "${BASE}/wiki/CompatNote?format=md" 2>/dev/null || true)"
[[ "${page}" == *"${PAGE_V3}"* ]] || die_incompatible "the edit made by the previous version did not read back"
say "  edit reads back: OK"

# ---- 5. ERROR lines of the previous version ------------------------------------------------------------
docker logs "${OLD}" >"${WORK}/old.log" 2>&1 \
    || { tail -5 "${WORK}/old.log" >&2; cannot_run "cannot read the log of the previous version (docker logs ${OLD})"; }
ERR_RE='"log\.level"[[:space:]]*:[[:space:]]*"(ERROR|FATAL)"|^(ERROR|FATAL)[: ]|^[0-9]{2}-[A-Za-z]{3}-[0-9]{4} [0-9:.]+ SEVERE|\] (ERROR|FATAL) '
grep -E "${ERR_RE}" "${WORK}/old.log" > "${WORK}/old.errors" || true
grep -Ev '^[[:space:]]*(#|$)' "${ALLOW}" > "${WORK}/allow.patterns" 2>/dev/null || : > "${WORK}/allow.patterns"
# grep -v: exit 0 = some line is not accepted, 1 = every line is accepted; anything else is a failure
# of the check itself (e.g. a pattern grep cannot use) and must not read as "nothing disallowed".
grep -Ev -f "${WORK}/allow.patterns" "${WORK}/old.errors" > "${WORK}/old.errors.bad"; grc=$?
[[ "${grc}" == 0 || "${grc}" == 1 ]] || cannot_run "grep failed (exit ${grc}) while checking the allow file patterns"
if [[ -s "${WORK}/old.errors.bad" ]]; then
    echo "ERROR lines in the previous version's log that bin/compat-check.allow does not accept:" >&2
    head -20 "${WORK}/old.errors.bad" >&2
    die_incompatible "$(wc -l < "${WORK}/old.errors.bad" | tr -d ' ') disallowed ERROR line(s) from ${FROM}"
fi
say "  previous version's log: $(wc -l < "${WORK}/old.errors" | tr -d ' ') ERROR line(s), all allowed"

echo "COMPATIBLE: ${FROM} runs on the database and pages this build leaves behind."
exit 0
