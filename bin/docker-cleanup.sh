#!/usr/bin/env bash
#
# bin/docker-cleanup.sh — sweep Docker resources leaked by THIS repo's
# integration-test suite: stale per-module IT postgres/keycloak/authentik
# containers left behind when a module's build dies before Maven's
# post-integration-test `pg-stop` teardown runs, a leftover shared IT
# embedder compose stack, whatever a killed bin/compat-check.sh,
# bin/backup/verify-restore.sh or bin/e2e/bluegreen-e2e.sh left, and the
# anonymous volumes of our databases.
#
# Each IT module pom already force-removes ITS OWN stale container at
# `initialize` (see wikantik-it-tests/pom.xml, execution id pg-cleanup-stale),
# but that only self-heals on that module's next run and never reclaims
# volumes an already-removed container left behind. This script is the
# standing, repo-wide sweep for what's left after a crashed run.
#
# Every resource this script can touch is matched by an EXACT allowlisted
# name/label/content-check derived from this repo (poms, compose files, the
# pinned pgvector image tag) — never a wildcard, never a blanket prune. It is
# designed to be impossible to point at another project's containers or
# volumes on a shared dev box (this machine also runs Pressroom, Roller,
# and a Grafana/Alloy agent).
#
# See docs/wikantik-pages/DebuggingFailingIntegrationTests.md (stale pgvector
# containers / the port 55432 collision) for the manual procedure this
# automates.
#
# Scope:
#   1. Stale IT containers, by EXACT name only:
#        wikantik-pg-<it-module-artifactId>
#        wikantik-kc-<it-module-artifactId>                        (only modules whose pom declares it)
#        wikantik-authentik-{redis,db,server,worker}-<it-module-artifactId>  (only modules whose pom declares it)
#      <it-module-artifactId> is discovered by listing the wikantik-it-test-*
#      directories under wikantik-it-tests/ (equal to each module's real
#      Maven artifactId); which of the kc/authentik variants apply to a given
#      module is discovered by grepping THAT module's own pom.xml for the
#      literal alias pattern — never assumed.
#   2. The leftover shared IT embedder: `docker compose -p wikantik-embed-test
#      -f docker/docker-compose.embeddings.yml stop` — stopped, never removed,
#      so its volume never becomes prune-eligible. The named
#      wikantik-embed-test_ollama-models volume caches a ~600 MB model and is
#      never removed. wikantik-embed-dev (the developer's own running
#      embedder) is a different compose project and is never referenced
#      anywhere in this script.
#   3. What a killed run of a script left (each cleans up after itself on every
#      exit it can trap; a SIGKILL or a reboot is not one):
#        bin/compat-check.sh          wikantik-compat-{db,new,old,seed}-<run>, its
#                                     volumes, network and wikantik:compat-* images
#        bin/backup/verify-restore.sh wikantik-verify-restore-<pid>
#      <run> starts with the script's process id in hex. While that process still
#      runs the script, its resources are left alone. A finished
#      `compat-check.sh --keep` counts as dead: its resources go too.
#        bin/e2e/bluegreen-e2e.sh     the compose project wikantik-bge2e and this
#                                     checkout's target/bluegreen-e2e (root-owned
#                                     files there stop `mvn clean`), unless a run
#                                     holds the script's lock
#   4. Orphaned anonymous volumes of our databases: dangling, labelled
#      com.docker.volume.anonymous, and holding NOTHING but the empty mount
#      point <major>/docker. Our test databases keep their data in memory
#      (tmpfs), so that is all they ever leave. A volume with a database in it
#      is never touched: it belongs to another project on this machine
#      (Wikantik On-Call's end-to-end runs the same PostgreSQL major).
#   5. --prune-images (opt-in, OFF by default): `docker image prune -f`.
#      Called out separately because dangling images are machine-wide, not
#      scoped to this repo the way 1-4 are.
#
# This script NEVER calls `docker volume prune`, `docker container prune`,
# `docker system prune`, or any other blanket prune. If a change here would
# require one, that is the wrong design — extend the allowlist instead.
#
# Usage:
#   bin/docker-cleanup.sh [--apply] [--prune-images] [-h|--help]
#
# Dry-run by default: prints exactly what would be removed and exits 0
# without changing anything. Pass --apply to actually remove.
#
# Exit codes:
#   0   success (including "nothing to clean" / docker unreachable)
#   2   usage error (unknown argument)
#
# NOT `set -e`: like bin/run-tests.sh, this sweeps several independent
# resource classes and should keep going and report what it could even if
# one docker call for one class fails — a partial sweep beats an aborted one.
set -uo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "${REPO_ROOT}" || exit 1

print_help() {
    awk '/^#!/{next} !/^#/{exit} {sub(/^# ?/,""); print}' "$0"
}

APPLY=0
PRUNE_IMAGES=0
while [[ $# -gt 0 ]]; do
    case "$1" in
        --apply) APPLY=1; shift ;;
        --prune-images) PRUNE_IMAGES=1; shift ;;
        -h|--help) print_help; exit 0 ;;
        *)
            echo "docker-cleanup.sh: unknown argument: $1" >&2
            print_help >&2
            exit 2
            ;;
    esac
done

# _run CMD ARGS... — execute (or, without --apply, print) a DESTRUCTIVE
# command. Read-only discovery commands (docker ps / volume ls / run cat) are
# never routed through this — they must always execute so dry-run can report
# accurately on what it found.
_run() {
    if [[ "${APPLY}" -eq 0 ]]; then
        printf '[dry-run]'
        local arg
        for arg in "$@"; do
            if [[ "${arg}" == *[[:space:]\'\"\\]* ]]; then
                printf " '%s'" "${arg//\'/\'\\\'\'}"
            else
                printf ' %s' "${arg}"
            fi
        done
        printf '\n'
        return 0
    fi
    echo "+ $*"
    "$@"
}

if ! command -v docker >/dev/null 2>&1; then
    echo "docker-cleanup.sh: docker not found on PATH; nothing to do." >&2
    exit 0
fi
if ! docker info >/dev/null 2>&1; then
    echo "docker-cleanup.sh: docker daemon not reachable; nothing to do." >&2
    exit 0
fi

REMOVED_CONTAINERS=()
REMOVED_VOLUMES=()
REMOVED_OTHER=0
EMBEDDER_STOPPED=0

# ---------------------------------------------------------------------------
# 1. Stale IT containers
# ---------------------------------------------------------------------------

PGVECTOR_MAJOR="$(grep -oE '<pgvector\.image>[^<]+</pgvector\.image>' pom.xml \
    | sed -E 's#.*[:-]pg([0-9]+)</pgvector\.image>#\1#' || true)"
if [[ -z "${PGVECTOR_MAJOR}" ]]; then
    echo "docker-cleanup.sh: WARNING: could not read <pgvector.image> from pom.xml; skipping the anonymous volumes." >&2
fi

echo "== Stale IT containers =="
container_candidates=()
if [[ -d wikantik-it-tests ]]; then
    while IFS= read -r moddir; do
        [[ -n "${moddir}" ]] || continue
        artifact_id="$(basename "${moddir}")"
        pomfile="${moddir}/pom.xml"
        [[ -f "${pomfile}" ]] || continue

        # Every IT module activates the parent's pluginManagement-declared
        # docker-maven-plugin pg-start/pg-stop executions, so wikantik-pg-<id>
        # applies unconditionally. The kc/authentik variants are sidecars
        # only sso/scim-fullloop declare — confirmed per-module by grepping
        # THAT module's own pom, never assumed for the whole set.
        container_candidates+=("wikantik-pg-${artifact_id}")
        # shellcheck disable=SC2016  # literal fixed-string pattern (-F), not meant to expand
        if grep -qF 'wikantik-kc-${project.artifactId}' "${pomfile}"; then
            container_candidates+=("wikantik-kc-${artifact_id}")
        fi
        for role in redis db server worker; do
            if grep -qF "wikantik-authentik-${role}-\${project.artifactId}" "${pomfile}"; then
                container_candidates+=("wikantik-authentik-${role}-${artifact_id}")
            fi
        done
    done < <(find wikantik-it-tests -mindepth 1 -maxdepth 1 -type d -name 'wikantik-it-test-*' 2>/dev/null | sort)
fi

existing_containers="$(docker ps -a --format '{{.Names}}' 2>/dev/null || true)"
for name in "${container_candidates[@]+"${container_candidates[@]}"}"; do
    if printf '%s\n' "${existing_containers}" | grep -qFx "${name}"; then
        echo "  found: ${name}"
        if _run docker rm -f -v "${name}"; then
            REMOVED_CONTAINERS+=("${name}")
        else
            echo "  WARNING: failed to remove container ${name} (continuing sweep)" >&2
        fi
    fi
done
[[ ${#REMOVED_CONTAINERS[@]} -eq 0 ]] && echo "  none found"

# ---------------------------------------------------------------------------
# 2. Leftover shared IT embedder (compose project wikantik-embed-test).
#    wikantik-embed-dev — the developer's own running embedder — is a
#    different compose project and is deliberately never named below.
# ---------------------------------------------------------------------------

echo "== Shared IT embedder (wikantik-embed-test) =="
EMBED_COMPOSE_FILE="docker/docker-compose.embeddings.yml"
embed_present="$(docker compose -p wikantik-embed-test -f "${EMBED_COMPOSE_FILE}" ps -q 2>/dev/null || true)"
if [[ -n "${embed_present}" ]]; then
    echo "  found: wikantik-embed-test still running"
    # `stop`, not `down`: `down` removes the container, and removing the last
    # container that references wikantik-embed-test_ollama-models leaves that
    # ~600 MB model cache DANGLING for `docker volume prune` — the very cost
    # this sweep exists to avoid. A stopped container still references it.
    if _run docker compose -p wikantik-embed-test -f "${EMBED_COMPOSE_FILE}" stop; then
        EMBEDDER_STOPPED=1
    else
        echo "  WARNING: failed to tear down wikantik-embed-test (continuing sweep)" >&2
    fi
else
    echo "  not running"
fi

# ---------------------------------------------------------------------------
# 3. What a killed run of a script left
# ---------------------------------------------------------------------------

# _runs PID SCRIPT — true while process PID is still running SCRIPT (a reused id is some other command).
_runs() {
    { tr '\0' ' ' < "/proc/$1/cmdline"; } 2>/dev/null | grep -qF "$2"
}

# _dead_run NAME — true when NAME carries the id of a compat-check or verify-restore run that is over.
_dead_run() {
    if [[ "$1" =~ ^wikantik[-:]compat-(db|new|old|seed|pgdata|pages|work-new|work-old|net|build)-([0-9a-f]{5,8})[0-9a-f]{4}$ ]]; then
        ! _runs "$(( 16#${BASH_REMATCH[2]} ))" compat-check.sh
    elif [[ "$1" =~ ^wikantik-verify-restore-([0-9]+)$ ]]; then
        ! _runs "${BASH_REMATCH[1]}" verify-restore.sh
    else
        return 1
    fi
}

# _sweep_dead REMOVE-COMMAND... — remove every name on stdin that belongs to a dead run.
_sweep_dead() {
    local name
    while IFS= read -r name; do
        _dead_run "${name}" || continue
        echo "  found: ${name}"
        if _run "$@" "${name}" < /dev/null; then
            REMOVED_OTHER=$(( REMOVED_OTHER + 1 ))
        else
            echo "  WARNING: failed to remove ${name} (continuing sweep)" >&2
        fi
    done
}

echo "== Leftovers of killed script runs =="
# containers first: a volume, network or image in use cannot be removed
_sweep_dead docker rm -f -v <<<"${existing_containers}"
_sweep_dead docker volume rm < <(docker volume ls --format '{{.Name}}' 2>/dev/null || true)
_sweep_dead docker network rm < <(docker network ls --format '{{.Name}}' 2>/dev/null || true)
_sweep_dead docker rmi < <(docker image ls --format '{{.Repository}}:{{.Tag}}' wikantik 2>/dev/null || true)

BGE2E_LABEL="label=com.docker.compose.project=wikantik-bge2e"
BGE2E_LOCK="${XDG_RUNTIME_DIR:-/tmp}/wikantik-bge2e.lock"   # as in bin/e2e/bluegreen-e2e.sh
BGE2E_WORK="${BGE2E_WORK:-${REPO_ROOT}/target/bluegreen-e2e}"   # overridden by the tests only

# _remove_folder DIR — rm -rf, with a container for the files the app wrote as root.
# shellcheck disable=SC2329  # called through _run
_remove_folder() {
    rm -rf "$1" 2>/dev/null && return 0
    docker run --rm --network none -v "$1:/w" busybox sh -c 'rm -rf /w/* /w/.[!.]* /w/..?*' >/dev/null 2>&1
    rm -rf "$1"
}

bge2e_left="$(docker ps -a -q --filter "${BGE2E_LABEL}" 2>/dev/null
              docker volume ls -q --filter "${BGE2E_LABEL}" 2>/dev/null
              docker network ls -q --filter "${BGE2E_LABEL}" 2>/dev/null)"
if [[ -z "${bge2e_left}" && ! -d "${BGE2E_WORK}" ]]; then
    :
elif [[ -e "${BGE2E_LOCK}" ]] && ! flock -n "${BGE2E_LOCK}" true; then
    echo "  wikantik-bge2e: a blue/green end-to-end is running; left alone"
else
    if [[ -n "${bge2e_left}" ]]; then
        echo "  found: compose project wikantik-bge2e"
        # From an empty folder: compose finds the project by its label and picks up no compose file.
        bge2e_dir="$(mktemp -d)"
        if ( cd "${bge2e_dir}" && _run docker compose -p wikantik-bge2e down -v --remove-orphans --timeout 30 ); then
            REMOVED_OTHER=$(( REMOVED_OTHER + 1 ))
        else
            echo "  WARNING: failed to tear down wikantik-bge2e (continuing sweep)" >&2
        fi
        rmdir "${bge2e_dir}" 2>/dev/null || true
    fi
    if [[ -d "${BGE2E_WORK}" ]]; then
        echo "  found: ${BGE2E_WORK}"
        if _run _remove_folder "${BGE2E_WORK}"; then
            REMOVED_OTHER=$(( REMOVED_OTHER + 1 ))
        else
            echo "  WARNING: failed to remove ${BGE2E_WORK} (continuing sweep)" >&2
        fi
    fi
fi
[[ ${REMOVED_OTHER} -eq 0 ]] && echo "  none found"

# ---------------------------------------------------------------------------
# 4. Orphaned anonymous volumes of our databases
# ---------------------------------------------------------------------------

echo "== Orphaned anonymous volumes of our databases (an empty ${PGVECTOR_MAJOR:-?}/docker) =="
if [[ -n "${PGVECTOR_MAJOR}" ]]; then
    mounts=()
    while IFS= read -r vol; do
        [[ -n "${vol}" ]] && mounts+=(-v "${vol}:/vol/${vol}:ro")
    done < <(docker volume ls -f dangling=true -f label=com.docker.volume.anonymous --format '{{.Name}}' 2>/dev/null || true)
    if [[ ${#mounts[@]} -gt 0 ]]; then
        # One line per volume: its name, then the first paths inside it (three are enough to tell).
        # shellcheck disable=SC2016  # expanded by the container's shell
        listing="$(docker run --rm --network none "${mounts[@]}" busybox sh -c \
            'cd /vol && for v in *; do echo "$v" $(cd "$v" && find . -mindepth 1 | head -n 3); done' 2>/dev/null)" \
            || echo "  WARNING: could not look inside the anonymous volumes; none removed" >&2
        while read -r vol inside; do
            [[ "${inside}" == "./${PGVECTOR_MAJOR} ./${PGVECTOR_MAJOR}/docker" ]] || continue
            echo "  found: ${vol}"
            if _run docker volume rm "${vol}" < /dev/null; then
                REMOVED_VOLUMES+=("${vol}")
            else
                echo "  WARNING: failed to remove volume ${vol} (continuing sweep)" >&2
            fi
        done <<<"${listing}"
    fi
fi
[[ ${#REMOVED_VOLUMES[@]} -eq 0 ]] && echo "  none found"

# ---------------------------------------------------------------------------
# 5. Dangling images — opt-in, machine-wide (not scoped to this repo)
# ---------------------------------------------------------------------------

if [[ "${PRUNE_IMAGES}" -eq 1 ]]; then
    echo "== Dangling images (--prune-images: machine-wide, NOT repo-scoped) =="
    _run docker image prune -f
else
    echo "== Dangling images: skipped (pass --prune-images to include; this is machine-wide, not repo-scoped) =="
fi

# ---------------------------------------------------------------------------
# Summary
# ---------------------------------------------------------------------------

echo
echo "== Summary =="
echo "  containers removed: ${#REMOVED_CONTAINERS[@]}"
echo "  volumes removed:    ${#REMOVED_VOLUMES[@]}"
echo "  of killed runs:     ${REMOVED_OTHER}"
echo "  embedder torn down: $([[ ${EMBEDDER_STOPPED} -eq 1 ]] && echo yes || echo no)"
if [[ "${APPLY}" -eq 0 ]]; then
    echo "  (dry-run — pass --apply to actually remove)"
fi

exit 0
