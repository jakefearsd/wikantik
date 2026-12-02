#!/bin/bash
# Wikantik database migration runner.
#
# Applies any pending V*.sql files from the migrations/ directory to a
# Wikantik PostgreSQL database. Tracks applied versions in the
# schema_migrations table so re-runs only execute new migrations.
#
# Usage:
#   ./migrate.sh [--status | --check | --pending] [--help]
#
#   (no argument)  apply every pending migration
#   --status       list the applied versions
#   --check        change nothing; exit 0 when nothing is pending, 3 when
#                  something is
#   --pending      change nothing; print the pending versions, one per line
#
# Two runners can share one database: applying takes a session-level advisory
# lock (hashtext('wikantik.migrate')), reads the applied set only after
# holding it, and gives up with exit 1 if the lock is not free in time.
# --status, --check and --pending take no lock.
#
# Environment variables (with defaults):
#   DB_NAME      wikantik   target database
#   DB_APP_USER  wikantik   role granted DML access in each migration
#   PGHOST       localhost
#   PGPORT       5432
#   PGUSER       migrate    role that runs migrations. Created by
#                           create-migrate-user.sh; needs CREATE on schema
#                           public and (one-time) extensions pre-installed
#                           by a superuser. Override with PGUSER=postgres
#                           if you have not yet provisioned the migrate role.
#   PGPASSWORD              optional
#   MIGRATE_LOCK_TIMEOUT    300; seconds to wait for the migration lock.
#                           Must be a whole number of at least 1.
#   DB_EXPORTER_PASSWORD    optional; only used when the V031 monitoring-role
#                           migration is applied. When unset, V031 leaves the
#                           wikantik_exporter role NOLOGIN.
#
# Each migration and its schema_migrations row run in one transaction
# (psql --single-transaction), so a failure leaves neither the migration's
# changes nor a row behind.
#
# Exit codes: 0 done (or nothing pending for --check), 1 failed, the applied
# versions could not be read, or lock not obtained, 2 bad argument or
# MIGRATE_LOCK_TIMEOUT, 3 --check found pending.
set -euo pipefail

SCRIPT_DIR="$( cd "$( dirname "${BASH_SOURCE[0]}" )" && pwd )"
MIGRATIONS_DIR="${SCRIPT_DIR}/migrations"

DB_NAME="${DB_NAME:-wikantik}"
DB_APP_USER="${DB_APP_USER:-wikantik}"
export PGHOST="${PGHOST:-localhost}"
export PGPORT="${PGPORT:-5432}"
export PGUSER="${PGUSER:-migrate}"

# Unset means 300. Set but empty is an error, not a default.
LOCK_TIMEOUT="${MIGRATE_LOCK_TIMEOUT-300}"
LOCK_SQL_KEY="hashtext('wikantik.migrate')"

RED="\033[0;31m"
GREEN="\033[0;32m"
YELLOW="\033[1;33m"
NC="\033[0m"

print_ok()   { echo -e "${GREEN}✓${NC} $*"; }
print_warn() { echo -e "${YELLOW}!${NC} $*"; }
print_err()  { echo -e "${RED}✗${NC} $*" >&2; }

psql_args=(
    --no-psqlrc
    --quiet
    --tuples-only
    --no-align
    -v ON_ERROR_STOP=1
    -v "app_user=${DB_APP_USER}"
    -v "exporter_password=${DB_EXPORTER_PASSWORD:-}"
    -d "${DB_NAME}"
)

usage() {
    awk '/^#!/{next} !/^#/{exit} {sub(/^# ?/,""); print}' "$0"
}

mode=apply
for arg in "$@"; do
    case "$arg" in
        -h|--help)
            usage; exit 0 ;;
        --status)  mode=status ;;
        --check)   mode=check ;;
        --pending) mode=pending ;;
        *)
            print_err "Unknown argument: ${arg}"; usage; exit 2 ;;
    esac
done

if [[ "${mode}" == "status" ]]; then
    echo "Applied migrations in ${DB_NAME}:"
    psql "${psql_args[@]}" -c \
        "SELECT version || '  ' || applied_at FROM schema_migrations ORDER BY version;" \
        || { print_err "Could not read schema_migrations (not initialised?)"; exit 1; }
    exit 0
fi

if [[ ! "${LOCK_TIMEOUT}" =~ ^[0-9]+$ ]] || (( 10#${LOCK_TIMEOUT} < 1 )); then
    print_err "MIGRATE_LOCK_TIMEOUT must be a whole number of seconds, at least 1 (got '${LOCK_TIMEOUT}')"
    exit 2
fi
LOCK_TIMEOUT=$(( 10#${LOCK_TIMEOUT} ))

if [[ ! -d "${MIGRATIONS_DIR}" ]]; then
    print_err "Migrations directory not found: ${MIGRATIONS_DIR}"
    exit 1
fi

# Check we can reach the database before doing anything else.
if ! psql "${psql_args[@]}" -c 'SELECT 1;' >/dev/null 2>&1; then
    print_err "Could not connect to database ${DB_NAME} as ${PGUSER}@${PGHOST}:${PGPORT}"
    print_err "Set PGHOST/PGPORT/PGUSER/PGPASSWORD/DB_NAME env vars if defaults are wrong."
    exit 1
fi

# A failed read must never look like "nothing applied": it ends the script.
read_failed() {
    print_err "could not read schema_migrations in ${DB_NAME} as ${PGUSER}; stopping"
    exit 1
}

# Sets tracker to t or f: does schema_migrations exist?
read_tracker() {
    tracker=$(psql "${psql_args[@]}" -c "SELECT to_regclass('public.schema_migrations') IS NOT NULL;") || read_failed
    tracker="${tracker//[[:space:]]/}"
    [[ "${tracker}" == "t" || "${tracker}" == "f" ]] || read_failed
}

# Fills pending[] with the migration files not yet recorded as applied, and
# applied_count with how many versions the database has recorded.
load_pending() {
    declare -A applied_set=()
    local v path version rows
    applied_count=0
    read_tracker
    if [[ "${tracker}" == "t" ]]; then
        rows=$(psql "${psql_args[@]}" -c "SELECT version FROM schema_migrations ORDER BY version;") || read_failed
        while IFS= read -r v; do
            if [[ -n "${v}" ]]; then applied_set["${v}"]=1; fi
        done <<< "${rows}"
        applied_count=${#applied_set[@]}
    fi
    pending=()
    for path in "${MIGRATIONS_DIR}"/V*.sql; do
        [[ -e "${path}" ]] || continue
        version="$(basename "${path}" .sql)"
        if [[ -z "${applied_set[${version}]:-}" ]]; then
            pending+=("${path}")
        fi
    done
}

if [[ "${mode}" == "check" || "${mode}" == "pending" ]]; then
    load_pending
    if [[ "${mode}" == "pending" ]]; then
        for path in "${pending[@]}"; do
            basename "${path}" .sql
        done
        exit 0
    fi
    [[ ${#pending[@]} -eq 0 ]] && exit 0
    exit 3
fi

# --- Take the migration lock -------------------------------------------------
# A background psql holds a session-level advisory lock for the life of this
# script. It reads commands from a pipe, so when this script ends for any
# reason (even SIGKILL) the pipe closes, psql exits and the server drops the
# lock. lock_timeout also bounds the wait if the script dies while queued.
trap '' PIPE
coproc LOCKER {
    PGAPPNAME=wikantik-migrate-lock exec psql "${psql_args[@]}"
}
lock_pid="${LOCKER_PID}"
lock_in="${LOCKER[1]}"
lock_out="${LOCKER[0]}"

release_lock() {
    { exec {lock_in}>&-; } 2>/dev/null || true
    kill "${lock_pid}" 2>/dev/null || true
    wait "${lock_pid}" 2>/dev/null || true
}
trap release_lock EXIT
trap 'exit 143' TERM
trap 'exit 130' INT

lock_failed() {
    print_err "could not get the migration lock within ${LOCK_TIMEOUT} s (another migrate.sh is running, or the lock session ended)"
    exit 1
}

printf "SET lock_timeout = '%ss';\nSELECT 'LOCKED' FROM (SELECT pg_advisory_lock(%s)) AS held;\n" \
    "${LOCK_TIMEOUT}" "${LOCK_SQL_KEY}" >&"${lock_in}" 2>/dev/null || lock_failed
reply=""
if ! read -r -t $(( LOCK_TIMEOUT + 10 )) -u "${lock_out}" reply || [[ "${reply}" != "LOCKED" ]]; then
    lock_failed
fi
echo "SET lock_timeout = 0;" >&"${lock_in}" 2>/dev/null || lock_failed

# Fails unless the lock session still answers within 5 s. Without that session
# the lock is gone and another runner could be applying migrations.
lock_alive() {
    local answer=""
    echo "SELECT 1;" >&"${lock_in}" 2>/dev/null || return 1
    read -r -t 5 -u "${lock_out}" answer || return 1
    [[ "${answer}" == "1" ]]
}

# Migrations must not inherit the lock pipe, or its end would not close when
# this script dies while a migration is still running.
run_psql() {
    psql "${psql_args[@]}" "$@" {lock_in}>&- {lock_out}<&-
}

# Bootstrap the tracker. V001 creates schema_migrations itself, but we
# cannot query the table before it exists, so we apply V001 unconditionally
# the first time (its CREATE TABLE IF NOT EXISTS makes this safe).
read_tracker
if [[ "${tracker}" == "f" ]]; then
    print_warn "schema_migrations table not found — bootstrapping from V001"
    run_psql --single-transaction -f "${MIGRATIONS_DIR}/V001__schema_migrations.sql" \
        -c "INSERT INTO schema_migrations (version) VALUES ('V001__schema_migrations') ON CONFLICT DO NOTHING;"
    print_ok "V001__schema_migrations applied"
fi

load_pending

if [[ ${#pending[@]} -eq 0 ]]; then
    print_ok "Database ${DB_NAME} is up to date (${applied_count} migrations applied)"
    exit 0
fi

echo "Applying ${#pending[@]} pending migration(s) to ${DB_NAME}:"
for path in "${pending[@]}"; do
    version="$(basename "${path}" .sql)"
    if ! lock_alive; then
        print_err "lost the migration lock before ${version} — aborting"
        exit 1
    fi
    echo "  → ${version}"
    if run_psql --single-transaction -f "${path}" \
        -c "INSERT INTO schema_migrations (version) VALUES ('${version}') ON CONFLICT DO NOTHING;"; then
        print_ok "${version} applied"
    else
        print_err "${version} failed — aborting"
        exit 1
    fi
done

print_ok "All migrations applied"
