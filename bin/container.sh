#!/usr/bin/env bash
#
# bin/container.sh — top-level wrapper around docker compose for the
# Wikantik container stack. Drives build, run, logs, exec, backup, and
# restore against the canonical service set (db, wikantik, backup; wikantik-blue
# and wikantik-green under blue/green) defined in the docker-compose*.yml files
# at the repo root. Acts on the local Docker daemon only (it never uses ssh);
# bin/remote.sh runs it on the production host.
#
# Subcommands:
#   build [--no-cache] [--pull]   build the wikantik image
#   up [-d|--detach]              start the stack (foreground by default)
#   down [--volumes]              stop and remove containers
#   restart [SERVICE]             recreate one service (default: wikantik)
#   ps                            show container status
#   logs [-f|--follow] [SERVICE]  stream logs (default: wikantik)
#   shell [SERVICE]               exec /bin/bash (default: wikantik)
#   psql [-- PSQL_ARGS...]        exec psql in the db service as POSTGRES_USER
#   migrate                       run bin/db/migrate.sh inside the wikantik container
#   backup [TIER]                 trigger a backup via the prod backup sidecar
#                                 (TIER ∈ daily|weekly|monthly, default daily)
#   restore PATH                  restore from /backups/<tier>/<date>/ via sidecar
#   smoke-test [--keep]           bring up the test stack (base + test overlay,
#                                 project wikantik-test), hit /api/health, tear
#                                 down (--keep leaves it running). Verifies the
#                                 build before a release.
#
# Environments (-e / --env):
#   dev    (default) base + docker-compose.dev.yml — local dev overlays
#   prod   base + docker-compose.prod.yml          — backup sidecar enabled
#   test   base + docker-compose.test.yml          — alt ports (18080/15432),
#          project wikantik-test (own containers + volumes, dev/prod untouched)
#   base   base only                               — no overlays
#
# Blue/green (-e prod only): when the file .topology in the repo root says `bluegreen`
# (written by bin/bluegreen.sh enable), docker-compose.bluegreen.yml is added, the service
# name `wikantik` given to logs, shell, restart, migrate or ps means the active slot
# (bin/bluegreen.sh active; exit 1 when there is none), and `up` becomes
# `up --no-recreate` (--force-recreate is refused). `down` stops everything. In the single
# topology, `-e prod up` refuses (exit 2) while a wikantik-blue or wikantik-green container exists.
#
# Usage:
#   bin/container.sh --help                         # this help
#   bin/container.sh <subcommand> --help            # subcommand-specific help
#   bin/container.sh -e prod up -d                  # production-style start
#   bin/container.sh logs -f wikantik               # tail wikantik logs
#   bin/container.sh psql -- -c '\dt'               # list tables
#   bin/container.sh smoke-test                     # ephemeral up/health/down
#
# Configuration:
#   .env at repo root provides POSTGRES_*, WIKANTIK_*, MCP_* variables that
#   docker compose substitutes into the compose files. Copy from
#   .env.example for a starting point.
#   WIKANTIK_HOST_PORT  host port for the wikantik service; -e test and
#                       smoke-test default it to 18080 (an explicit value wins).
#   POSTGRES_USER / POSTGRES_DB  used by `psql` (default wikantik / wikantik).
#
# Exit codes:
#   0   success
#   1   subcommand error (build failed, container not found, etc.)
#   2   usage error (unknown subcommand, missing args)

set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "${REPO_ROOT}"

# ---------- Help / usage --------------------------------------------------

print_main_help() {
    awk '/^#!/{next} !/^#/{exit} {sub(/^# ?/,""); print}' "$0"
}

print_subhelp() {
    case "$1" in
        build)      cat <<'EOF'
build — build the wikantik image (multi-stage: Maven + Vite + Tomcat).

Usage: bin/container.sh [-e ENV] build [--no-cache] [--pull]

Options:
  --no-cache    discard the build cache (slow; full rebuild)
  --pull        pull base images before build

Notes:
  - The build is independent of -e ENV (the same Wikantik.war ships to all
    environments) — this command always uses the base docker-compose.yml.
  - Subsequent `up` invocations pick up the image automatically.
EOF
            ;;
        up)         cat <<'EOF'
up — start the stack.

Usage: bin/container.sh [-e ENV] up [-d|--detach]

Options:
  -d, --detach  start in the background (default: foreground, Ctrl-C to stop)

Equivalent to:
  docker compose -f docker-compose.yml -f docker-compose.<env>.yml up [-d]

-e prod, single topology: refused (exit 2) while a wikantik-blue or wikantik-green
container exists (a single-mode writer beside a slot); see bin/bluegreen.sh.
EOF
            ;;
        down)       cat <<'EOF'
down — stop and remove containers (volumes preserved by default).

Usage: bin/container.sh [-e ENV] down [--volumes]

Options:
  --volumes     also remove pgdata, wikantik-pages, wikantik-work, etc.
                ⚠ DESTROYS local content. There is no confirmation prompt.
EOF
            ;;
        restart)    cat <<'EOF'
restart — recreate a service without rebuilding the image.

Usage: bin/container.sh [-e ENV] restart [SERVICE]
  SERVICE: db | wikantik | backup (default: wikantik)
EOF
            ;;
        ps)         echo "ps — show container status. Aliases docker compose ps." ;;
        logs)       cat <<'EOF'
logs — show container logs.

Usage: bin/container.sh [-e ENV] logs [-f|--follow] [SERVICE]
  SERVICE: db | wikantik | backup (default: wikantik)
  -f, --follow:  stream new lines as they arrive (Ctrl-C to stop).
EOF
            ;;
        shell)      cat <<'EOF'
shell — exec /bin/bash in a running container.

Usage: bin/container.sh [-e ENV] shell [SERVICE]
  SERVICE: db | wikantik | backup (default: wikantik)
EOF
            ;;
        psql)       cat <<'EOF'
psql — exec psql in the db container as POSTGRES_USER.

Usage: bin/container.sh [-e ENV] psql [-- PSQL_ARGS...]

Examples:
  bin/container.sh psql -- -c '\dt'              # list tables
  bin/container.sh psql -- -c 'SELECT version()' # PG version
  bin/container.sh psql                          # interactive prompt
EOF
            ;;
        migrate)    cat <<'EOF'
migrate — run bin/db/migrate.sh inside the wikantik container.

Usage: bin/container.sh [-e ENV] migrate [--status]

Notes:
  - entrypoint.sh runs migrations on container start automatically. This
    subcommand is for ad-hoc runs against a live container without
    restarting it (e.g. when a new V*.sql is added during a long-running
    deployment).
  - --status reports the applied-migration list without applying anything.
EOF
            ;;
        backup)     cat <<'EOF'
backup — trigger a backup via the prod backup sidecar.

Usage: bin/container.sh [-e ENV] backup [TIER]
  TIER: daily | weekly | monthly (default: daily)

Requires:
  - -e prod (the backup sidecar is only defined in docker-compose.prod.yml).
  - The backup sidecar must be running (it's started by `up` under -e prod).

Output lands in ./backups/<tier>/<YYYY-MM-DD>/ on the host.
EOF
            ;;
        restore)    cat <<'EOF'
restore — restore both the database and page tree from a backup snapshot.

Usage: bin/container.sh [-e ENV] restore /backups/<tier>/<YYYY-MM-DD>

Procedure (this command runs steps 3 + 4):
  1. Ensure the app containers are stopped and db + backup are running
     (bin/remote.sh restore does this; never `down`, which removes both).
  2. Identify the snapshot path: ls ./backups/daily/
  3. Run this command with the path inside the sidecar's mount.
  4. Start wikantik back up: bin/container.sh up -d.

Requires -e prod (sidecar lives in the prod compose file).
EOF
            ;;
        smoke-test) cat <<'EOF'
smoke-test — bring up the test stack, hit /api/health, tear down.

Usage: bin/container.sh smoke-test [--keep]

Procedure (docker-compose.test.yml is an overlay, so the base compose is
always included; -p wikantik-test namespaces containers and volumes):
  1. docker compose -p wikantik-test -f docker-compose.yml \
       -f docker-compose.test.yml up -d --build   (WIKANTIK_HOST_PORT=18080)
  2. Poll http://localhost:18080/api/health until UP (or 60s timeout)
  3. Tear down with `down -v` (unless --keep; the -v only removes the
     wikantik-test_* volumes, never dev/prod state)

Returns 0 if the wikantik container reports healthy; 1 if anything in
build / start / health-check fails. Pure verification — does not affect
the dev or prod stacks (wikantik on 18080, db on 15432, own project name).
EOF
            ;;
        *)
            echo "Unknown subcommand: $1" >&2
            return 2
            ;;
    esac
}

# ---------- Compose file selection ---------------------------------------

# Default environment is "dev" — matches the operator's most-common case.
ENV=dev
COMPOSE_BASE=(-f docker-compose.yml)
# docker-compose.test.yml is an OVERLAY (deltas only) — it always rides on the
# base compose. -p wikantik-test namespaces containers AND volumes away from
# the dev/prod stacks, so the smoke-test's `down -v` can never destroy their
# state. Used by `-e test` and the smoke-test subcommand.
COMPOSE_TEST=(-p wikantik-test "${COMPOSE_BASE[@]}" -f docker-compose.test.yml)

while [[ $# -gt 0 ]]; do
    case "$1" in
        -h|--help)
            if [[ -n "${2:-}" && "${2:-}" != "-"* ]]; then
                # `bin/container.sh --help <subcommand>` — show subcommand help.
                shift
                print_subhelp "$1"
                exit 0
            fi
            print_main_help
            exit 0
            ;;
        -e|--env)
            if [[ $# -lt 2 ]]; then echo "container.sh: $1 needs a value (dev | prod | test | base)" >&2; exit 2; fi
            ENV="$2"
            shift 2
            ;;
        *)
            break
            ;;
    esac
done

case "${ENV}" in
    dev)
        COMPOSE_FILES=("${COMPOSE_BASE[@]}" -f docker-compose.dev.yml)
        ;;
    prod)
        COMPOSE_FILES=("${COMPOSE_BASE[@]}" -f docker-compose.prod.yml)
        ;;
    test)
        COMPOSE_FILES=("${COMPOSE_TEST[@]}")
        # The base compose defaults the host port to 8080 — move the test
        # stack to 18080 so it can run alongside a bare-metal Tomcat. An
        # operator-supplied WIKANTIK_HOST_PORT still wins.
        export WIKANTIK_HOST_PORT="${WIKANTIK_HOST_PORT:-18080}"
        ;;
    base)
        COMPOSE_FILES=("${COMPOSE_BASE[@]}")
        ;;
    *)
        echo "Unknown env: ${ENV} (expected dev | prod | test | base)" >&2
        exit 2
        ;;
esac

# ---------- Blue/green topology (-e prod only) ----------------------------
# The marker file .topology in the repo root holds `bluegreen` on a host switched with
# bin/bluegreen.sh; absent (or anything else) is the single topology. In blue/green the overlay
# is added, and the service name `wikantik` means the active slot (see resolve_service_args).
TOPOLOGY=single
if [[ "${ENV}" == "prod" && -e .topology ]]; then
    # A marker that exists but cannot be read is an error, never "single".
    if ! marker="$(tr -d '[:space:]' < .topology)"; then
        echo "container.sh: cannot read ${REPO_ROOT}/.topology; refusing to guess the topology." >&2
        exit 1
    fi
    if [[ "${marker}" == "bluegreen" ]]; then
        TOPOLOGY=bluegreen
        COMPOSE_FILES+=(-f docker-compose.bluegreen.yml)
    fi
fi

# resolve_service_args ARGS...  — sets SVC_ARGS to ARGS with every `wikantik` replaced by the
# active slot's service (bin/bluegreen.sh active). Unchanged in the single topology. Asked
# lazily: a command that names no `wikantik` needs no active slot.
SVC_ARGS=()
resolve_service_args() {
    SVC_ARGS=("$@")
    [[ "${TOPOLOGY}" == "bluegreen" ]] || return 0
    local i slot=""
    for i in "${!SVC_ARGS[@]}"; do
        [[ "${SVC_ARGS[$i]}" == "wikantik" ]] || continue
        if [[ -z "${slot}" ]]; then
            slot="$("${REPO_ROOT}/bin/bluegreen.sh" active)" || slot=""
            if [[ "${slot}" != "wikantik-blue" && "${slot}" != "wikantik-green" ]]; then
                echo "container.sh: blue/green topology, but there is no active slot (neither wikantik-blue nor wikantik-green is serving)." >&2
                echo "              Inspect with: bin/bluegreen.sh status" >&2
                exit 1
            fi
        fi
        SVC_ARGS[i]="${slot}"
    done
}

# ---------- Subcommand dispatch ------------------------------------------

if [[ $# -eq 0 ]]; then
    print_main_help
    exit 0
fi

SUBCOMMAND="$1"
shift

# Per-subcommand --help
if [[ "${1:-}" == "-h" || "${1:-}" == "--help" ]]; then
    print_subhelp "${SUBCOMMAND}"
    exit 0
fi

case "${SUBCOMMAND}" in
    build)
        # Always build against the base compose (one image fits all envs).
        exec docker compose "${COMPOSE_BASE[@]}" build "$@"
        ;;
    up)
        if [[ "${TOPOLOGY}" == "bluegreen" ]]; then
            # Start what is missing, never recreate a running slot: recreating is `bluegreen.sh
            # release`'s job, and recreating both slots at once would be an outage.
            has_no_recreate=0
            for a in "$@"; do
                case "${a}" in
                    --force-recreate)
                        echo "container.sh: up --force-recreate is refused in the blue/green topology; use bin/bluegreen.sh release IMAGE." >&2
                        exit 2 ;;
                    --no-recreate) has_no_recreate=1 ;;
                    wikantik)
                        # Naming a profile-gated service activates its profile: it would start a
                        # single-mode writer beside the slots.
                        echo "container.sh: up wikantik is refused in the blue/green topology (it would start a single-mode writer beside wikantik-blue and wikantik-green); use bin/bluegreen.sh." >&2
                        exit 2 ;;
                esac
            done
            if [[ "${has_no_recreate}" -eq 0 ]]; then set -- "$@" --no-recreate; fi
        elif [[ "${ENV}" == "prod" ]]; then
            # Single topology beside slot containers (an interrupted bin/bluegreen.sh enable, or a lost
            # .topology): starting the single container would put a single-mode writer next to a
            # lease-mode one. Any project on the host counts: slot services exist only in blue/green.
            # One docker ps per service: Docker ANDs repeated label filters, so a single call naming both
            # services would match nothing.
            slots=""
            for slot_svc in wikantik-blue wikantik-green; do
                if ! found="$(docker ps -a --filter "label=com.docker.compose.service=${slot_svc}" --format '{{.Names}}')"; then
                    echo "container.sh: cannot list containers (docker ps failed); not starting the single topology blind." >&2
                    exit 1
                fi
                if [[ -n "${found}" ]]; then slots+="${found}"$'\n'; fi
            done
            if [[ -n "${slots}" ]]; then
                echo "container.sh: up is refused in the single topology: blue/green slot containers exist: $(tr '\n' ' ' <<<"${slots}")" >&2
                echo "              (a single-mode wikantik beside a slot is two writers). Check bin/bluegreen.sh status; use bin/bluegreen.sh," >&2
                echo "              or remove the slot containers, before starting the single container." >&2
                exit 2
            fi
        fi
        exec docker compose "${COMPOSE_FILES[@]}" up "$@"
        ;;
    down)
        exec docker compose "${COMPOSE_FILES[@]}" down "$@"
        ;;
    restart)
        resolve_service_args "${1:-wikantik}"
        exec docker compose "${COMPOSE_FILES[@]}" restart "${SVC_ARGS[0]}"
        ;;
    ps)
        resolve_service_args "$@"
        exec docker compose "${COMPOSE_FILES[@]}" ps "${SVC_ARGS[@]+"${SVC_ARGS[@]}"}"
        ;;
    logs)
        # Default to following wikantik if no service given and -f not specified.
        if [[ $# -eq 0 ]]; then
            set -- wikantik
        fi
        resolve_service_args "$@"
        exec docker compose "${COMPOSE_FILES[@]}" logs "${SVC_ARGS[@]}"
        ;;
    shell)
        resolve_service_args "${1:-wikantik}"
        exec docker compose "${COMPOSE_FILES[@]}" exec "${SVC_ARGS[0]}" /bin/bash
        ;;
    psql)
        # Pop a leading `--` so callers can pass psql flags transparently.
        if [[ "${1:-}" == "--" ]]; then shift; fi
        exec docker compose "${COMPOSE_FILES[@]}" exec db \
            psql -U "${POSTGRES_USER:-wikantik}" -d "${POSTGRES_DB:-wikantik}" "$@"
        ;;
    migrate)
        resolve_service_args wikantik
        exec docker compose "${COMPOSE_FILES[@]}" exec "${SVC_ARGS[0]}" \
            /opt/wikantik/db/migrate.sh "$@"
        ;;
    backup)
        if [[ "${ENV}" != "prod" ]]; then
            echo "backup requires -e prod (sidecar is only in docker-compose.prod.yml)" >&2
            exit 2
        fi
        tier="${1:-daily}"
        exec docker compose "${COMPOSE_FILES[@]}" exec backup \
            /usr/local/bin/backup.sh "${tier}"
        ;;
    restore)
        if [[ "${ENV}" != "prod" ]]; then
            echo "restore requires -e prod (sidecar is only in docker-compose.prod.yml)" >&2
            exit 2
        fi
        if [[ $# -eq 0 ]]; then
            echo "restore: missing path argument (e.g. /backups/daily/2026-03-21)" >&2
            exit 2
        fi
        exec docker compose "${COMPOSE_FILES[@]}" exec backup \
            /usr/local/bin/restore.sh "$1"
        ;;
    smoke-test)
        keep=0
        if [[ "${1:-}" == "--keep" ]]; then keep=1; fi
        # Alt host port so the stack stays clear of a bare-metal Tomcat on
        # 8080 (the base compose default); an explicit override still wins.
        export WIKANTIK_HOST_PORT="${WIKANTIK_HOST_PORT:-18080}"
        echo "Bringing up test stack (base + docker-compose.test.yml, project wikantik-test)..."
        docker compose "${COMPOSE_TEST[@]}" up -d --build
        echo "Waiting for /api/health (port ${WIKANTIK_HOST_PORT})..."
        for _ in $(seq 1 30); do
            if curl -sfo /dev/null "http://localhost:${WIKANTIK_HOST_PORT}/api/health"; then
                echo "  health UP"
                if [[ "${keep}" -eq 0 ]]; then
                    echo "Tearing down test stack..."
                    docker compose "${COMPOSE_TEST[@]}" down -v
                else
                    echo "Test stack left running (--keep). Tear down with:"
                    echo "  bin/container.sh -e test down --volumes"
                fi
                exit 0
            fi
            sleep 2
        done
        echo "  health did NOT come up within 60s — see logs:" >&2
        docker compose "${COMPOSE_TEST[@]}" logs --tail=80 wikantik >&2
        if [[ "${keep}" -eq 0 ]]; then
            docker compose "${COMPOSE_TEST[@]}" down -v >/dev/null 2>&1 || true
        fi
        exit 1
        ;;
    *)
        echo "Unknown subcommand: ${SUBCOMMAND}" >&2
        echo "Run: bin/container.sh --help" >&2
        exit 2
        ;;
esac
