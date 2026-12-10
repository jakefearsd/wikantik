#!/usr/bin/env bash
# Tests for `bin/remote.sh pg-upgrade` and `pg-rollback`. The ssh stub logs every remote command (and its stdin) to a
# trace and answers the queries pg-upgrade asks from canned FAKE_* knobs; nothing touches a real host.
#
# Knobs (environment of the run): FAKE_BG (1, the default: blue/green host; 0: single), FAKE_VERSION
# (server_version_num before the swap, default 180007), FAKE_NEW_VERSION (after, default 190000),
# FAKE_VOLUME_EXISTS=1, FAKE_VOLUME_ATTACHED (container ids using the target volume), FAKE_VOLUME_FILE
# (a non-directory found in it), FAKE_AVAIL (bytes free), FAKE_DBSIZE, FAKE_BEFORE_COUNTS /
# FAKE_AFTER_COUNTS, FAKE_CURSOR_BAD (rows the post-rebase cursor check reports, default 0),
# FAKE_SSH_FAIL_ON=<regex> (exit 1 when the remote command matches). The raw stdin of the Nth remote
# command is kept in ${FAKE_TRACE}.in.N. The sandbox holds a copy of docs/admin/BackupAndRecovery.md,
# where pg-upgrade reads the work-cursor rebase block.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "${REPO_ROOT}"

TMPS=()
cleanup() { local d; for d in "${TMPS[@]+"${TMPS[@]}"}"; do [[ -d "${d}" ]] && rm -rf "${d}"; done; return 0; }
trap cleanup EXIT
fail() { echo "FAIL: $*" >&2; exit 1; }
ok()   { echo "ok: $*"; }

CONFIG_JSON='{"name":"repo","services":{"db":{"image":"pgvector/pgvector:0.8.7-pg19@sha256:abc","volumes":[{"type":"volume","source":"pgdata19","target":"/var/lib/postgresql"}]},"backup":{"image":"postgres:19.0-alpine@sha256:def"}},"volumes":{"pgdata19":{"name":"repo_pgdata19"}}}'

# setup — a sandbox with remote.sh, a remote.env and the stubs; sets SB.
setup() {
    SB="$(mktemp -d)"; TMPS+=("${SB}")
    mkdir -p "${SB}/bin" "${SB}/stub" "${SB}/docs/admin"
    cp bin/remote.sh "${SB}/bin/"
    cp docs/admin/BackupAndRecovery.md "${SB}/docs/admin/"
    cat > "${SB}/remote.env" <<EOF
REMOTE_HOST=test.example.invalid
REMOTE_USER=tester
REMOTE_REPO_DIR=/tmp/repo
REMOTE_PAGES_DIR=/tmp/pages
REMOTE_BACKUP_DIR=/tmp/backups
SSH_CONTROL_DIR=${SB}/cm
RESTORE_ACTIVE_WAIT=0
EOF
    printf '%s\n' "${CONFIG_JSON}" > "${SB}/config.json"
    cat > "${SB}/stub/ssh" <<'STUB'
#!/usr/bin/env bash
cmd="${*: -1}"
stdin=""
n="$(grep -c '^CMD:' "${FAKE_TRACE}" || true)"; n=$((n + 1))
if [ ! -t 0 ]; then cat > "${FAKE_TRACE}.in.${n}"; stdin="$(cat "${FAKE_TRACE}.in.${n}")"; fi
echo "CMD: ${cmd}" >> "${FAKE_TRACE}"
[ -z "${stdin}" ] || echo "STDIN: $(printf '%s' "${stdin}" | tr '\n' ' ')" >> "${FAKE_TRACE}"
if [ -n "${FAKE_SSH_FAIL_ON:-}" ] && printf '%s' "${cmd}" | grep -Eq "${FAKE_SSH_FAIL_ON}"; then
    echo "stub: failing on request" >&2; exit 1
fi
case "${cmd}" in
    *"up -d --no-deps db"*) touch "${FAKE_TRACE}.swapped" ;;
esac
swapped=0; [ -e "${FAKE_TRACE}.swapped" ] && swapped=1
case "${cmd}" in
    *.topology*) [ "${FAKE_BG:-1}" = 1 ] && echo bluegreen; exit 0 ;;
    *"ps -aq --filter volume="*) [ -z "${FAKE_VOLUME_ATTACHED:-}" ] || echo "${FAKE_VOLUME_ATTACHED}"; exit 0 ;;
    *"find /v "*) [ -z "${FAKE_VOLUME_FILE:-}" ] || echo "${FAKE_VOLUME_FILE}"; exit 0 ;;
    *"config --format json"*) cat "${FAKE_CONFIG}"; exit 0 ;;
    *"volume inspect"*) if [ "${FAKE_VOLUME_EXISTS:-0}" = 1 ]; then echo yes; else echo no; fi; exit 0 ;;
    *"Config.Image"*) echo "pgvector/pgvector:0.8.6-pg18"; echo "${FAKE_RUN_VOLUME:-repo_pgdata}"; exit 0 ;;
    *"Destination"*) echo "${FAKE_RUN_VOLUME:-repo_pgdata}"; exit 0 ;;
    *"cat "*"/.pg-upgrade-state 2>/dev/null"*) [ -z "${FAKE_STATE:-}" ] || printf '%b\n' "${FAKE_STATE}"; exit 0 ;;
    *"volume ls"*) printf '%b\n' "${FAKE_VOLUMES:-repo_pgdata}"; exit 0 ;;
    *pg_dumpall*) echo "ALTER ROLE wikantik WITH LOGIN;"; echo "CREATE ROLE wikantik_exporter;"; exit 0 ;;
    *DockerRootDir*) echo "${FAKE_AVAIL:-100000000000}"; exit 0 ;;
    *"pg_dump --version"*) echo "pg_dump (PostgreSQL) 19.0"; exit 0 ;;
    *"cat /backups/daily/LATEST"*) echo 2026-12-10; exit 0 ;;
    *Health.Status*) exit 0 ;;
esac
case "${stdin}" in
    *server_version_num*) if [ "${swapped}" = 1 ]; then echo "${FAKE_NEW_VERSION:-190000}"; else echo "${FAKE_VERSION:-180007}"; fi ;;
    *pg_database_size*) echo "${FAKE_DBSIZE:-1000000}" ;;
    *query_to_xml*) if [ "${swapped}" = 1 ]; then printf '%b\n' "${FAKE_AFTER_COUNTS:-a 1\nb 2}"; else printf '%b\n' "${FAKE_BEFORE_COUNTS:-a 1\nb 2}"; fi ;;
    *pg_auth_members*) if [ "${swapped}" = 1 ]; then printf '%b\n' "${FAKE_ROLES_AFTER:-role wikantik login=t super=t\\nrole wikantik_exporter login=t super=f}"; else printf '%b\n' "${FAKE_ROLES_BEFORE:-role wikantik login=t super=t\\nrole wikantik_exporter login=t super=f}"; fi ;;
    *indisvalid*) echo "${FAKE_INVALID_INDEXES:-0}" ;;
    *pg_extension*) echo "${FAKE_VECTOR:-1}" ;;
    *"e.tx > c.tx"*) echo "${FAKE_CURSOR_BAD:-0}" ;;
esac
exit 0
STUB
    chmod +x "${SB}/stub/ssh"
}

# run_pgu — runs pg-upgrade in the sandbox; sets OUT, RC, TRACE.
run_pgu() {
    RC=0
    : > "${SB}/trace"; rm -f "${SB}/trace.swapped" "${SB}"/trace.in.*
    OUT="$(PATH="${SB}/stub:${PATH}" FAKE_TRACE="${SB}/trace" FAKE_CONFIG="${SB}/config.json" \
           "${SB}/bin/remote.sh" pg-upgrade 2>&1 </dev/null)" || RC=$?
    TRACE="$(cat "${SB}/trace")"
}

# line_of REGEX [AFTER] — number of the first trace CMD line after AFTER matching REGEX; empty if none.
line_of() {
    printf '%s\n' "${TRACE}" | grep -n '^CMD:' | awk -F: -v a="${2:-0}" '$1>a' \
        | grep -E -m1 -- "$1" | cut -d: -f1 || true
}
need() { local n; n="$(line_of "$@")"; [[ -n "${n}" ]] || fail "trace lacks /$1/ (after ${2:-0})"$'\n'"${TRACE}"; echo "${n}"; }
cmds() { printf '%s\n' "${TRACE}" | grep '^CMD:' || true; }

test_artifacts_stay_on_host() {
    setup; FAKE_BG=1 run_pgu
    [[ "${RC}" -eq 0 ]] || fail "rc=${RC}: ${OUT}"
    ! cmds | grep -Eq '/backups/[^ ]*(before\.txt|after\.txt|roles\.txt|globals\.sql)' \
        || fail "an artifact is written under /backups (BACKUP_DIR is pulled off-box)"
    local f
    for f in before.txt after.txt roles.txt globals.sql; do
        cmds | grep 'cat > ' | grep -q "/tmp/repo/.pg-upgrade/2026-12-10-${f}" || fail "no write of ${f} under .pg-upgrade/"
    done
    local w
    while IFS= read -r w; do
        printf '%s' "${w}" | grep -q 'umask 077' || fail "artifact write without umask 077: ${w}"
        printf '%s' "${w}" | grep -q 'chmod 700 /tmp/repo/.pg-upgrade' || fail "directory not mode 700: ${w}"
        printf '%s' "${w}" | grep -q 'chmod 600 ' || fail "file not mode 600: ${w}"
    done < <(cmds | grep '\.pg-upgrade/' | grep 'cat > ')
    ok "pg_upgrade artifacts stay on the host, private"
}

# The trace greps cannot tell a mis-parsed remote command from a working one, so this EXECUTES the
# generated remote commands with bash -c, away from the repo dir, against a fake docker that records
# its working directory and stdin.
test_remote_commands_execute_correctly() {
    setup
    local repo="${SB}/repo" home="${SB}/home" log="${SB}/docker.log"
    sed -i "s#/tmp/repo#${repo}#" "${SB}/remote.env"
    mkdir -p "${repo}" "${home}" "${SB}/fakebin"
    : > "${repo}/docker-compose.yml"
    cat > "${SB}/fakebin/docker" <<'FAKE'
#!/usr/bin/env bash
{ echo "PWD=${PWD}"; echo "ARGS=$*"; echo "LAST=${*: -1}"; } >> "${FAKE_DOCKER_LOG}"
if [ ! -t 0 ]; then cat > "${FAKE_DOCKER_LOG}.stdin.$$"; fi
exit 0
FAKE
    chmod +x "${SB}/fakebin/docker"
    FAKE_VOLUME_EXISTS=1 run_pgu
    [[ "${RC}" -eq 0 ]] || fail "rc=${RC}: ${OUT}"
    local gfile="${repo}/.pg-upgrade/2026-12-10-globals.sql"
    mkdir -p "${repo}/.pg-upgrade"
    printf 'ALTER ROLE x;\nCREATE ROLE y;\n' > "${gfile}"

    # exec_cmd REGEX [STDIN-FILE] — run the first traced command matching REGEX, in $HOME-like dir, fake docker first.
    exec_cmd() {
        local c; c="$(cmds | grep -E -m1 -- "$1" | sed 's/^CMD: //')"
        [[ -n "${c}" ]] || fail "no traced command matches /$1/"
        : > "${log}"; rm -f "${log}".stdin.*
        ( cd "${home}" && PATH="${SB}/fakebin:${PATH}" FAKE_DOCKER_LOG="${log}" bash -c "${c}" < "${2:-/dev/null}" ) \
            || fail "executing /$1/ failed: ${c}"
    }

    exec_cmd 'globals\.sql \|.*exec -T db'
    grep -qx "PWD=${repo}" "${log}" || fail "globals apply: docker ran outside the repo dir: $(cat "${log}")"
    cmp -s "${gfile}" "${log}".stdin.* || fail "globals apply: docker did not receive the globals file on stdin"

    exec_cmd 'pg_dumpall'
    grep -qx "PWD=${repo}" "${log}" || fail "pg_dumpall: docker ran outside the repo dir: $(cat "${log}")"

    printf 'a 1\nb 2\n' > "${SB}/counts.in"
    rm -rf "${repo}/.pg-upgrade"
    exec_cmd "cat > .*2026-12-10-before\\.txt" "${SB}/counts.in"
    cmp -s "${SB}/counts.in" "${repo}/.pg-upgrade/2026-12-10-before.txt" || fail "save: content differs"
    [[ "$(stat -c %a "${repo}/.pg-upgrade/2026-12-10-before.txt")" == 600 ]] || fail "save: file not mode 600"
    [[ "$(stat -c %a "${repo}/.pg-upgrade")" == 700 ]] || fail "save: directory not mode 700"

    # The empty-volume probe: a throwaway container of the OLD image, the volume read-only, no network.
    exec_cmd 'find /v '
    grep -qxF "ARGS=run --rm --network none -v repo_pgdata19:/v:ro pgvector/pgvector:0.8.6-pg18 sh -c find /v -mindepth 1 ! -type d -print -quit" "${log}" \
        || fail "volume probe args: $(cat "${log}")"

    # The TCP wait runs pg_isready in the sidecar; \$POSTGRES_USER must reach the container unexpanded.
    exec_cmd 'pg_isready'
    grep -qx "PWD=${repo}" "${log}" || fail "pg_isready: docker ran outside the repo dir: $(cat "${log}")"
    local script; script="$(sed -n 's/^LAST=//p' "${log}")"
    mkdir -p "${SB}/pgbin"
    printf '#!/bin/sh\necho "$*" >> "%s"\n' "${SB}/isready.log" > "${SB}/pgbin/pg_isready"; chmod +x "${SB}/pgbin/pg_isready"
    : > "${SB}/isready.log"
    PATH="${SB}/pgbin:${PATH}" POSTGRES_USER=wkuser sh -c "${script}" || fail "the TCP wait script failed: ${script}"
    grep -qx -- "-q -h db -U wkuser" "${SB}/isready.log" || fail "pg_isready args: $(cat "${SB}/isready.log")"

    # The snapshot copy: inside the sidecar, from the daily snapshot to a private, checksum-verified directory.
    exec_cmd 'cp -a /backups/daily/'
    script="$(sed -n 's/^LAST=//p' "${log}")"
    [[ "${script}" =~ ^mkdir\ -p\ /backups/pg-upgrade-snapshot\ \&\&\ test\ !\ -e\ (/backups/pg-upgrade-snapshot/[0-9]{8}T[0-9]{6}Z)\ \&\&\ cp\ -a\ /backups/daily/2026-12-10\ ([^ ]+)\ \&\&\ cd\ ([^ ]+)\ \&\&\ sha256sum\ -c\ checksums\.sha256$ ]] \
        || fail "snapshot copy script: ${script}"
    [[ "${BASH_REMATCH[1]}" == "${BASH_REMATCH[2]}" && "${BASH_REMATCH[2]}" == "${BASH_REMATCH[3]}" ]] || fail "snapshot copy paths differ: ${script}"
    ok "pg_upgrade remote commands execute in the repo dir with the right stdin"
}

test_help_names_it() {
    setup
    out="$(PATH="${SB}/stub:${PATH}" "${SB}/bin/remote.sh" pg-upgrade --help 2>&1)" || fail "--help failed"
    echo "${out}" | grep -q "pg-upgrade" || fail "no help text"
    ok "pg-upgrade --help"
}

test_steps_in_order() {
    setup; FAKE_BG=1 run_pgu
    [[ "${RC}" -eq 0 ]] || fail "pg-upgrade failed rc=${RC}: ${OUT}"$'\n'"${TRACE}"
    local a b c d cp e f t g v h
    a="$(need 'docker rm -f')"
    b="$(need 'up -d --no-deps backup' "${a}")"
    c="$(need 'rm -s -f wikantik-blue wikantik-green' "${b}")"
    d="$(need 'backup daily' "${c}")"
    cp="$(need 'exec -T backup .*cp -a /backups/daily/2026-12-10 /backups/pg-upgrade-snapshot/.*sha256sum -c' "${d}")"
    e="$(need 'rm -s -f db' "${cp}")"
    f="$(need 'up -d --no-deps db' "${e}")"
    t="$(need 'exec -T backup .*pg_isready -q -h db' "${f}")"
    g="$(need 'restore /backups/pg-upgrade-snapshot/[0-9]{8}T[0-9]{6}Z' "${t}")"
    v="$(need 'cat >> .*pg-upgrade-state' "${g}")"
    h="$(need 'reset-lease' "${v}")"
    need 'up -d --no-recreate' "${h}" >/dev/null
    printf '%s\n' "${TRACE}" | grep -A1 -m1 '^CMD: cat >> .*pg-upgrade-state' | grep -q '^STDIN: verified=20' \
        || fail "the first state append is not verified="$'\n'"${TRACE}"
    echo "${OUT}" | grep -q 'pg-upgrade 1/9' || fail "no step banner"
    echo "${OUT}" | grep -q 'pg-upgrade 9/9' || fail "no 9/9 banner"
    printf '%s\n' "${TRACE}" | grep -q 'old_volume=repo_pgdata' || fail "state file lacks old_volume"
    printf '%s\n' "${TRACE}" | grep -q 'new_volume=repo_pgdata19' || fail "state file lacks new_volume"
    printf '%s\n' "${TRACE}" | grep -Eq 'snapshot=/backups/pg-upgrade-snapshot/[0-9]{8}T[0-9]{6}Z' || fail "state file lacks the snapshot copy"
    printf '%s\n' "${TRACE}" | grep -q 'finished=' || fail "state file lacks finished"
    ok "pg_upgrade_steps_in_order"
}

# A single-topology host recreates db on the empty new volume at any plain `up -d`: refused before anything else.
test_single_topology_refused() {
    setup; FAKE_BG=0 run_pgu
    [[ "${RC}" -eq 2 ]] || fail "expected exit 2, got ${RC}: ${OUT}"
    echo "${OUT}" | grep -q 'blue/green' || fail "refusal does not say blue/green: ${OUT}"
    echo "${OUT}" | grep -q '1.27' || fail "refusal does not point at the runbook: ${OUT}"
    [[ "$(cmds | wc -l)" -eq 1 ]] || fail "more than the topology query ran: $(cmds)"
    ok "pg_upgrade refuses the single topology"
}

test_dry_run_trace() {
    setup
    out="$(DRY_RUN_TOPOLOGY=bluegreen PATH="${SB}/stub:${PATH}" "${SB}/bin/remote.sh" --dry-run pg-upgrade 2>&1 </dev/null)" \
        || fail "dry run failed: ${out}"
    for p in 'rm -f' 'no-deps backup' 'rm -s -f' 'backup daily' 'cp -a /backups/daily/' 'rm -s -f db' 'no-deps db' 'pg_isready' 'restore /backups/pg-upgrade-snapshot/' 'reset-lease'; do
        echo "${out}" | grep -q -- "${p}" || fail "dry run lacks ${p}"$'\n'"${out}"
    done
    local rc=0
    out="$(PATH="${SB}/stub:${PATH}" "${SB}/bin/remote.sh" --dry-run pg-upgrade 2>&1 </dev/null)" || rc=$?
    [[ "${rc}" -eq 2 ]] || fail "dry run without DRY_RUN_TOPOLOGY: expected exit 2, got ${rc}: ${out}"
    echo "${out}" | grep -q 'DRY_RUN_TOPOLOGY=bluegreen' || fail "dry-run refusal does not name DRY_RUN_TOPOLOGY: ${out}"
    ok "pg_upgrade dry run prints the full plan"
}

test_takes_deploy_lock() {
    setup; run_pgu
    [[ "${RC}" -eq 0 ]] || fail "rc=${RC}: ${OUT}"
    need 'flock' >/dev/null
    local l g; l="$(need 'flock')"; g="$(need 'rm -s -f db')"
    [[ "${l}" -lt "${g}" ]] || fail "lock not taken before the swap"
    ok "pg_upgrade_takes_deploy_lock"
}

# noop_ok — the server is already on 19 and the run must be a noop (exit 0, nothing changed).
noop_ok() {
    [[ "${RC}" -eq 0 ]] || fail "rc=${RC}: ${OUT}"
    echo "${OUT}" | grep -q 'already on PostgreSQL 19' || fail "no already-on message: ${OUT}"
    ! cmds | grep -q 'rm -' || fail "no-op ran rm"
    ! cmds | grep -q 'flock' || fail "no-op took the lock"
}

test_noop_when_already_on_target() {
    # no state file, no other pgdata volume (after the old volume's cleanup)
    setup; FAKE_VERSION=190000 FAKE_RUN_VOLUME=repo_pgdata19 FAKE_VOLUMES=repo_pgdata19 run_pgu
    noop_ok
    ok "pg_upgrade_noop_when_already_on_target (no state, no other volume)"
    # finished state naming the running volume
    setup; FAKE_VERSION=190000 FAKE_RUN_VOLUME=repo_pgdata19 FAKE_VOLUMES='repo_pgdata19\nrepo_pgdata' \
        FAKE_STATE='old_volume=repo_pgdata\nnew_volume=repo_pgdata19\nfinished=2026-12-10T10:00:00Z' run_pgu
    noop_ok
    ok "pg_upgrade noop with a finished state file"
    # verified (step 8 passed) without finished (step 9 failed): the database is good
    setup; FAKE_VERSION=190000 FAKE_RUN_VOLUME=repo_pgdata19 FAKE_VOLUMES='repo_pgdata19\nrepo_pgdata' \
        FAKE_STATE='old_volume=repo_pgdata\nnew_volume=repo_pgdata19\nverified=2026-12-10T10:00:00Z' run_pgu
    noop_ok
    echo "${OUT}" | grep -q 'starts nothing' || fail "the no-op does not say it starts nothing: ${OUT}"
    ok "pg_upgrade noop with a verified, unfinished state file"
    # a rollback, then a second upgrade that verified
    setup; FAKE_VERSION=190000 FAKE_RUN_VOLUME=repo_pgdata19 FAKE_VOLUMES='repo_pgdata19\nrepo_pgdata' \
        FAKE_STATE='old_volume=repo_pgdata\nnew_volume=repo_pgdata19\nfinished=2026-12-10T10:00:00Z\nrolled_back=2026-12-10T11:00:00Z\nverified=2026-12-10T12:00:00Z' run_pgu
    noop_ok
    ok "pg_upgrade noop when a newer verified follows a rollback"
}

test_same_major_ambiguous_refused() {
    # no state file, the old volume still exists: the running 19 may be empty
    setup; FAKE_VERSION=190000 FAKE_RUN_VOLUME=repo_pgdata19 FAKE_VOLUMES='repo_pgdata19\nrepo_pgdata' run_pgu
    [[ "${RC}" -eq 2 ]] || fail "expected exit 2, got ${RC}: ${OUT}"
    echo "${OUT}" | grep -qw 'repo_pgdata' || fail "does not name the old volume: ${OUT}"
    ! cmds | grep -q 'rm -' || fail "refusal ran rm"
    ! cmds | grep -q 'flock' || fail "refusal took the lock"
    # state file without finished=
    setup; FAKE_VERSION=190000 FAKE_RUN_VOLUME=repo_pgdata19 FAKE_VOLUMES='repo_pgdata19\nrepo_pgdata' \
        FAKE_STATE='old_volume=repo_pgdata\nnew_volume=repo_pgdata19' run_pgu
    [[ "${RC}" -eq 2 ]] || fail "unfinished state: expected exit 2, got ${RC}: ${OUT}"
    echo "${OUT}" | grep -qw 'repo_pgdata' || fail "does not name the old volume: ${OUT}"
    ! cmds | grep -q 'rm -' || fail "refusal ran rm"
    # finished state, but for another volume
    setup; FAKE_VERSION=190000 FAKE_RUN_VOLUME=repo_pgdata19 FAKE_VOLUMES='repo_pgdata19' \
        FAKE_STATE='new_volume=repo_other\nfinished=2026-12-10T10:00:00Z' run_pgu
    [[ "${RC}" -eq 2 ]] || fail "mismatched state: expected exit 2, got ${RC}: ${OUT}"
    # finished, then rolled back: the running volume holds the pre-rollback data, not the live data
    setup; FAKE_VERSION=190000 FAKE_RUN_VOLUME=repo_pgdata19 FAKE_VOLUMES='repo_pgdata19\nrepo_pgdata' \
        FAKE_STATE='old_volume=repo_pgdata\nnew_volume=repo_pgdata19\nfinished=2026-12-10T10:00:00Z\nrolled_back=2026-12-10T11:00:00Z' run_pgu
    [[ "${RC}" -eq 2 ]] || fail "rolled back state: expected exit 2, got ${RC}: ${OUT}"
    echo "${OUT}" | grep -q 'rolled_back' || fail "does not name the rollback: ${OUT}"
    ! cmds | grep -q 'rm -' || fail "refusal ran rm"
    ! cmds | grep -q 'flock' || fail "refusal took the lock"
    ok "pg_upgrade refuses an ambiguous same-major state"
}

test_refuses_older_target() {
    setup; FAKE_VERSION=200000 run_pgu
    [[ "${RC}" -eq 2 ]] || fail "expected exit 2, got ${RC}: ${OUT}"
    ! cmds | grep -q 'rm -' || fail "refusal ran rm"
    ok "pg_upgrade_refuses_older_target"
}

# Compose creates <project>_pgdata19 at any run or up of the new model (the release deploy does both), so an
# existing target volume is accepted when no container uses it and it holds nothing but directories.
test_existing_target_volume() {
    setup; FAKE_VOLUME_EXISTS=1 run_pgu
    [[ "${RC}" -eq 0 ]] || fail "empty, unattached: expected exit 0, got ${RC}: ${OUT}"
    echo "${OUT}" | grep -q 'repo_pgdata19 exists but is empty and attached to no container' || fail "no acceptance message: ${OUT}"
    local p f; p="$(need 'ps -aq --filter volume=repo_pgdata19')"; f="$(need 'find /v ' "${p}")"
    [[ "${f}" -lt "$(need 'flock')" ]] || fail "the volume probe ran after the lock"
    ok "pg_upgrade accepts an empty, unattached target volume"

    setup; FAKE_VOLUME_EXISTS=1 FAKE_VOLUME_ATTACHED=abc123 run_pgu
    [[ "${RC}" -eq 2 ]] || fail "attached: expected exit 2, got ${RC}: ${OUT}"
    echo "${OUT}" | grep -qw 'repo_pgdata19' || fail "does not name the volume: ${OUT}"
    echo "${OUT}" | grep -qw 'abc123' || fail "does not name the container: ${OUT}"
    ! cmds | grep -Eq 'rm -s -f|docker rm -f' || fail "refusal removed a container"
    ! cmds | grep -q 'flock' || fail "refusal took the lock"
    ! cmds | grep -q 'find /v ' || fail "probed an attached volume"
    ok "pg_upgrade refuses an attached target volume"

    setup; FAKE_VOLUME_EXISTS=1 FAKE_VOLUME_FILE=/v/19/docker/PG_VERSION run_pgu
    [[ "${RC}" -eq 2 ]] || fail "holds a file: expected exit 2, got ${RC}: ${OUT}"
    echo "${OUT}" | grep -qw 'repo_pgdata19' || fail "does not name the volume: ${OUT}"
    echo "${OUT}" | grep -q 'PG_VERSION' || fail "does not name the file: ${OUT}"
    ! cmds | grep -Eq 'rm -s -f|docker rm -f' || fail "refusal removed a container"
    ! cmds | grep -q 'flock' || fail "refusal took the lock"
    ok "pg_upgrade refuses a target volume that holds a file"
}

# M1: the target db and sidecar images are on the host before the lock; a failed pull refuses.
test_images_present_before_lock() {
    setup; run_pgu
    [[ "${RC}" -eq 0 ]] || fail "rc=${RC}: ${OUT}"
    local l a b; l="$(need 'flock')"
    a="$(need 'image inspect pgvector/pgvector:0.8.7-pg19@sha256:abc .*\|\| docker pull')"
    b="$(need 'image inspect postgres:19.0-alpine@sha256:def .*\|\| docker pull')"
    [[ "${a}" -lt "${l}" && "${b}" -lt "${l}" ]] || fail "images checked after the lock"
    setup; FAKE_SSH_FAIL_ON='image inspect postgres:19' run_pgu
    [[ "${RC}" -eq 2 ]] || fail "pull failure: expected exit 2, got ${RC}: ${OUT}"
    echo "${OUT}" | grep -q 'postgres:19.0-alpine' || fail "does not name the image: ${OUT}"
    ! cmds | grep -q 'rm -' || fail "refusal ran rm"
    ! cmds | grep -q 'flock' || fail "refusal took the lock"
    ok "pg_upgrade makes sure the target images are present before the lock"
}

test_snapshot_copy_failure_restarts_apps() {
    setup; FAKE_SSH_FAIL_ON='cp -a /backups/daily' run_pgu
    [[ "${RC}" -eq 1 ]] || fail "expected exit 1, got ${RC}: ${OUT}"
    ! cmds | grep -q 'rm -s -f db' || fail "db was removed after a failed snapshot copy"
    local d; d="$(need 'cp -a /backups/daily')"
    need 'up -d --no-recreate' "${d}" >/dev/null
    ok "pg_upgrade failed snapshot copy starts the apps again"
}

test_tcp_wait_failure_keeps_apps_down() {
    setup; FAKE_SSH_FAIL_ON='pg_isready' run_pgu
    [[ "${RC}" -eq 1 ]] || fail "expected exit 1, got ${RC}: ${OUT}"
    echo "${OUT}" | grep -q 'pg-rollback' || fail "no pg-rollback hint: ${OUT}"
    [[ -z "$(line_of 'globals\.sql \|')" && -z "$(line_of 'restore /backups/')" ]] || fail "went on after the TCP wait failed"
    [[ -z "$(line_of 'reset-lease')" ]] || fail "apps started"
    ok "pg_upgrade TCP readiness failure keeps apps down"
}

# I2: a failure after step 8 leaves a verified database; the message says so and how to start the apps.
test_step9_failure_reports_verified() {
    setup; FAKE_SSH_FAIL_ON='reset-lease' run_pgu
    [[ "${RC}" -eq 1 ]] || fail "expected exit 1, got ${RC}: ${OUT}"
    printf '%s\n' "${TRACE}" | grep -q '^STDIN: verified=20' || fail "verified= not recorded"
    ! printf '%s\n' "${TRACE}" | grep -q '^STDIN: finished=' || fail "finished= recorded on failure"
    echo "${OUT}" | grep -q 'VERIFIED' || fail "does not say the database is verified: ${OUT}"
    echo "${OUT}" | grep -q 'bin/bluegreen.sh reset-lease && bin/container.sh -e prod up -d --no-recreate' || fail "no start command: ${OUT}"
    ! echo "${OUT}" | grep -q 'pg-rollback <REF>' || fail "suggests a rollback of a verified database: ${OUT}"
    ok "pg_upgrade step-9 failure reports a verified database"
}

test_refuses_low_disk() {
    setup; FAKE_AVAIL=2000000 FAKE_DBSIZE=1000000 run_pgu
    [[ "${RC}" -eq 2 ]] || fail "expected exit 2, got ${RC}: ${OUT}"
    ! cmds | grep -q 'rm -' || fail "refusal ran rm"
    ok "pg_upgrade refuses low disk"
}

test_backup_failure_restarts_apps() {
    setup; FAKE_BG=1 FAKE_SSH_FAIL_ON='backup daily' run_pgu
    [[ "${RC}" -eq 1 ]] || fail "expected exit 1, got ${RC}: ${OUT}"
    ! cmds | grep -q 'rm -s -f db' || fail "db was removed after a failed backup"
    local d; d="$(need 'backup daily')"
    need 'up -d --no-recreate' "${d}" >/dev/null
    ok "pg_upgrade_backup_failure_restarts_apps"
}

test_count_mismatch_keeps_apps_down() {
    setup; FAKE_AFTER_COUNTS='a 1\nb 3' run_pgu
    [[ "${RC}" -eq 1 ]] || fail "expected exit 1, got ${RC}: ${OUT}"
    echo "${OUT}" | grep -q 'pg-rollback' || fail "no pg-rollback hint: ${OUT}"
    # I1: one recovery: roll back, remove the new volume, put the compose file back, re-run.
    ! echo "${OUT}" | grep -q 'remote.sh restore' || fail "suggests a bare restore: ${OUT}"
    echo "${OUT}" | grep -q 'docker volume rm repo_pgdata19' || fail "no volume removal step: ${OUT}"
    echo "${OUT}" | grep -q 'docker-compose.yml.pg-upgrade' || fail "no compose restore step: ${OUT}"
    echo "${OUT}" | grep -q 'bin/remote.sh pg-upgrade' || fail "no re-run step: ${OUT}"
    echo "${OUT}" | grep -Eq '/backups/pg-upgrade-snapshot/[0-9]{8}T[0-9]{6}Z' || fail "does not name the snapshot copy: ${OUT}"
    ! printf '%s\n' "${TRACE}" | grep -q '^STDIN: verified=' || fail "verified= recorded on a count mismatch"
    local g; g="$(need 'restore /backups/pg-upgrade-snapshot/')"
    [[ -z "$(line_of 'up -d' "${g}")" ]] || fail "apps started after a count mismatch"
    ok "pg_upgrade_count_mismatch_keeps_apps_down"
}

test_invalid_index_keeps_apps_down() {
    setup; FAKE_INVALID_INDEXES=2 run_pgu
    [[ "${RC}" -eq 1 ]] || fail "expected exit 1, got ${RC}"
    echo "${OUT}" | grep -q 'pg-rollback' || fail "no pg-rollback hint"
    ok "pg_upgrade invalid index keeps apps down"
}

test_globals_carried() {
    setup; FAKE_BG=1 run_pgu
    [[ "${RC}" -eq 0 ]] || fail "rc=${RC}: ${OUT}"
    local d rm sw ap rs
    d="$(need 'pg_dumpall .*--globals-only')"
    rm="$(need 'rm -s -f db')"
    [[ "${d}" -lt "${rm}" ]] || fail "globals dumped after the swap"
    printf '%s\n' "${TRACE}" | grep -q 'chmod 600 /tmp/repo/.pg-upgrade/2026-12-10-globals.sql' || fail "globals file not saved mode 600"
    # shellcheck disable=SC2016  # the literal remote text
    printf '%s\n' "${TRACE}" | grep -q 'CREATE ROLE \$POSTGRES_USER;' || fail "bootstrap role line not filtered"
    sw="$(need 'up -d --no-deps db')"
    ap="$(need 'globals\.sql \|.*exec -T db.*ON_ERROR_STOP' "${sw}")"
    rs="$(need 'restore /backups/pg-upgrade-snapshot/' "${sw}")"
    [[ "${ap}" -lt "${rs}" ]] || fail "globals applied after the restore"
    ok "pg_upgrade carries the global roles"
}

test_role_mismatch_keeps_apps_down() {
    setup; FAKE_ROLES_AFTER='role wikantik login=t super=t' run_pgu
    [[ "${RC}" -eq 1 ]] || fail "expected exit 1, got ${RC}: ${OUT}"
    echo "${OUT}" | grep -q 'pg-rollback' || fail "no pg-rollback hint: ${OUT}"
    local g; g="$(need 'restore /backups/pg-upgrade-snapshot/')"
    [[ -z "$(line_of 'up -d' "${g}")" ]] || fail "apps started after a role mismatch"
    ok "pg_upgrade role mismatch keeps apps down"
}

test_globals_apply_failure_keeps_apps_down() {
    setup; FAKE_SSH_FAIL_ON='globals\.sql \|' run_pgu
    [[ "${RC}" -eq 1 ]] || fail "expected exit 1, got ${RC}: ${OUT}"
    echo "${OUT}" | grep -q 'pg-rollback' || fail "no pg-rollback hint"
    [[ -z "$(line_of 'restore /backups/')" ]] || fail "restore ran after a failed globals apply"
    ok "pg_upgrade failed globals apply keeps apps down"
}

# ---------- work-notification cursor rebase (BackupAndRecovery section 5.3) ----------

REBASE_CMD='&& test -f docker-compose.yml && cat \| docker compose .* exec -T db sh -c .psql .*ON_ERROR_STOP=1'

# doc_block FILE — the lines inside the sql fence between the work-cursor-rebase markers (what psql must get).
doc_block() {
    awk '/<!-- work-cursor-rebase:begin -->/{b=1; next} /<!-- work-cursor-rebase:end -->/{b=0} b && /^```/{f++; next} b && f==1' "$1"
}

# line_of_stdin REGEX — number of the first trace STDIN line matching REGEX; empty if none.
line_of_stdin() { printf '%s\n' "${TRACE}" | grep -n '^STDIN:' | grep -E -m1 -- "$1" | cut -d: -f1 || true; }

test_rebase_after_checks_before_verified() {
    setup; run_pgu
    [[ "${RC}" -eq 0 ]] || fail "rc=${RC}: ${OUT}"
    local vec rb chk ver rl
    vec="$(line_of_stdin 'pg_extension')"; [[ -n "${vec}" ]] || fail "no vector check traced"
    rb="$(need "${REBASE_CMD}" "${vec}")"
    chk="$(line_of_stdin 'e\.tx > c\.tx')"; [[ -n "${chk}" && "${chk}" -gt "${rb}" ]] || fail "no cursor check after the rebase"
    ver="$(need 'cat >> .*pg-upgrade-state' "${chk}")"
    printf '%s\n' "${TRACE}" | sed -n "$((ver + 1))p" | grep -q '^STDIN: verified=' || fail "the append after the check is not verified="
    rl="$(need 'reset-lease' "${ver}")"
    [[ "$(line_of 'up -d --no-recreate|reset-lease' "${vec}")" -eq "${rl}" ]] || fail "an app start ran before verified="
    echo "${OUT}" | grep -q 'work-notification cursors rebased' || fail "no rebase line in the output: ${OUT}"
    ok "pg_upgrade rebases the work cursors after the checks, before verified= and the apps"
}

# Executes the traced rebase command with the stdin pg-upgrade sent: psql's stdin must be the doc block, byte for byte.
test_rebase_sql_reaches_psql() {
    setup
    local repo="${SB}/repo" home="${SB}/home" log="${SB}/docker.log"
    sed -i "s#/tmp/repo#${repo}#" "${SB}/remote.env"
    mkdir -p "${repo}" "${home}" "${SB}/fakebin"
    : > "${repo}/docker-compose.yml"
    cat > "${SB}/fakebin/docker" <<'FAKE'
#!/usr/bin/env bash
{ echo "PWD=${PWD}"; echo "ARGS=$*"; } >> "${FAKE_DOCKER_LOG}"
if [ ! -t 0 ]; then cat > "${FAKE_DOCKER_LOG}.stdin"; fi
exit 0
FAKE
    chmod +x "${SB}/fakebin/docker"
    run_pgu
    [[ "${RC}" -eq 0 ]] || fail "rc=${RC}: ${OUT}"
    local k c
    k="$(cmds | grep -n -E -m1 -- "${REBASE_CMD}" | cut -d: -f1 || true)"
    [[ -n "${k}" && -f "${SB}/trace.in.${k}" ]] || fail "no rebase command with stdin traced"$'\n'"${TRACE}"
    c="$(cmds | sed -n "${k}p" | sed 's/^CMD: //')"
    : > "${log}"; rm -f "${log}.stdin"
    ( cd "${home}" && PATH="${SB}/fakebin:${PATH}" FAKE_DOCKER_LOG="${log}" bash -c "${c}" < "${SB}/trace.in.${k}" ) \
        || fail "executing the rebase command failed: ${c}"
    grep -qx "PWD=${repo}" "${log}" || fail "rebase: docker ran outside the repo dir: $(cat "${log}")"
    # shellcheck disable=SC2016  # the literal text docker receives; the container expands it
    grep -q 'ARGS=compose .* exec -T db sh -c psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -v ON_ERROR_STOP=1' "${log}" \
        || fail "rebase: psql args: $(cat "${log}")"
    doc_block docs/admin/BackupAndRecovery.md > "${SB}/expected.sql"
    if ! grep -qx 'BEGIN;' "${SB}/expected.sql" || ! grep -qx 'COMMIT;' "${SB}/expected.sql"; then fail "the doc block itself is wrong"; fi
    cmp "${SB}/expected.sql" "${log}.stdin" || fail "psql's stdin differs from the doc block"
    ok "pg_upgrade sends the documented rebase block to psql byte for byte, in the repo dir"
}

test_rebase_failures_keep_apps_down() {
    local how
    for how in rebase check; do
        setup
        if [[ "${how}" == rebase ]]; then FAKE_SSH_FAIL_ON='&& cat \| docker compose' run_pgu; else FAKE_CURSOR_BAD=2 run_pgu; fi
        [[ "${RC}" -eq 1 ]] || fail "${how}: expected exit 1, got ${RC}: ${OUT}"
        echo "${OUT}" | grep -q 'pg-rollback' || fail "${how}: no pg-rollback hint: ${OUT}"
        echo "${OUT}" | grep -q 'FAILED after the switch' || fail "${how}: not the after-switch failure: ${OUT}"
        ! printf '%s\n' "${TRACE}" | grep -q '^STDIN: verified=' || fail "${how}: verified= recorded"
        [[ -z "$(line_of 'reset-lease|up -d --no-recreate' "$(need 'restore /backups/')")" ]] || fail "${how}: apps started"
    done
    ok "pg_upgrade rebase or cursor-check failure keeps apps down"
}

test_rebase_block_refusals() {
    local how
    for how in missing duplicated no-commit; do
        setup
        case "${how}" in
            missing) rm "${SB}/docs/admin/BackupAndRecovery.md" ;;
            duplicated) awk '/<!-- work-cursor-rebase:begin -->/{b=1} b{print} /<!-- work-cursor-rebase:end -->/{b=0}' \
                            docs/admin/BackupAndRecovery.md >> "${SB}/docs/admin/BackupAndRecovery.md" ;;
            no-commit) sed -i '/<!-- work-cursor-rebase:begin -->/,/<!-- work-cursor-rebase:end -->/{/^COMMIT;$/d}' \
                            "${SB}/docs/admin/BackupAndRecovery.md" ;;
        esac
        run_pgu
        [[ "${RC}" -eq 2 ]] || fail "${how}: expected exit 2, got ${RC}: ${OUT}"
        echo "${OUT}" | grep -q 'work-cursor-rebase' || fail "${how}: does not name the block: ${OUT}"
        ! cmds | grep -q 'flock' || fail "${how}: refusal took the lock"
        ! cmds | grep -Eq 'rm -s -f|docker rm -f' || fail "${how}: refusal removed a container"
    done
    ok "pg_upgrade refuses a missing, duplicated or incomplete rebase block"
}

test_help_names_it
test_steps_in_order
test_rebase_after_checks_before_verified
test_rebase_sql_reaches_psql
test_rebase_failures_keep_apps_down
test_rebase_block_refusals
test_single_topology_refused
test_dry_run_trace
test_takes_deploy_lock
test_noop_when_already_on_target
test_same_major_ambiguous_refused
test_refuses_older_target
test_existing_target_volume
test_images_present_before_lock
test_snapshot_copy_failure_restarts_apps
test_tcp_wait_failure_keeps_apps_down
test_step9_failure_reports_verified
test_refuses_low_disk
test_backup_failure_restarts_apps
test_count_mismatch_keeps_apps_down
test_invalid_index_keeps_apps_down
test_globals_carried
test_artifacts_stay_on_host
test_remote_commands_execute_correctly
test_role_mismatch_keeps_apps_down
test_globals_apply_failure_keeps_apps_down
# ---------- pg-rollback ----------

ROLLBACK_STATE='old_image=pgvector/pgvector:0.8.6-pg18\nold_volume=repo_pgdata\nnew_volume=repo_pgdata19\nsnapshot=/backups/daily/2026-12-10\nfinished=2026-12-10T10:00:00Z'

# git_sandbox — turns the sandbox into a git checkout: tag v-old has a pg18 compose file, HEAD a pg19 one.
git_sandbox() {
    ( cd "${SB}" && git init -q . \
      && git config user.email t@example.invalid && git config user.name t \
      && printf 'services:\n  db:\n    image: pgvector/pgvector:0.8.6-pg18@sha256:old\n    volumes:\n      - pgdata:/var/lib/postgresql\n' > docker-compose.yml \
      && git add docker-compose.yml && git commit -q -m old && git tag v-old \
      && printf 'services:\n  db:\n    image: pgvector/pgvector:0.8.7-pg19@sha256:new\n    volumes:\n      - pgdata19:/var/lib/postgresql\n' > docker-compose.yml \
      && git commit -q -am new )
}

# run_pgr ARGS... — runs pg-rollback in the sandbox; sets OUT, RC, TRACE. Env knobs pass through.
run_pgr() {
    RC=0
    : > "${SB}/trace"; rm -f "${SB}/trace.swapped" "${SB}"/trace.in.*
    OUT="$(PATH="${SB}/stub:${PATH}" FAKE_TRACE="${SB}/trace" FAKE_CONFIG="${SB}/config.json" \
           "${SB}/bin/remote.sh" pg-rollback "$@" 2>&1 </dev/null)" || RC=$?
    TRACE="$(cat "${SB}/trace")"
}

# rb_ok — a rollback that must have succeeded.
rb_ok() { [[ "${RC}" -eq 0 ]] || fail "rc=${RC}: ${OUT}"$'\n'"${TRACE}"; }

test_pg_rollback_steps_in_order() {
    setup; git_sandbox
    FAKE_BG=1 FAKE_VOLUME_EXISTS=1 FAKE_STATE="${ROLLBACK_STATE}" FAKE_VERSION=180007 FAKE_NEW_VERSION=180007 run_pgr v-old
    rb_ok
    local l a b c d e f t g h
    l="$(need 'flock')"
    a="$(need 'rm -s -f wikantik-blue wikantik-green' "${l}")"
    b="$(need 'rm -s -f db' "${a}")"
    c="$(need '\[ -e docker-compose.yml.pg-upgrade \] \|\| cp -p docker-compose.yml docker-compose.yml.pg-upgrade; \} && cat > docker-compose.yml.new && mv docker-compose.yml.new docker-compose.yml' "${b}")"
    d="${c}"
    e="$(need 'up -d --no-deps db' "${d}")"
    f="$(need 'Health.Status' "${e}")"
    t="$(need 'exec -T backup .*pg_isready -q -h db' "${f}")"
    f="$(need 'ps -q db .*Destination' "${t}")"
    g="$(need 'reset-lease' "${f}")"
    h="$(need 'up -d --no-recreate' "${g}")"
    [[ "${h}" -gt "${g}" ]] || fail "order"
    printf '%s\n' "${TRACE}" | grep -q 'STDIN: services: *db: *image: pgvector/pgvector:0.8.6-pg18' || fail "REF compose not shipped on stdin"
    ! cmds | grep -q 'docker-compose.prod.yml.*cat >' || fail "prod compose file was shipped"
    need 'cat >> .*pg-upgrade-state' "${h}" >/dev/null
    printf '%s\n' "${TRACE}" | grep -q 'STDIN: rolled_back=20' || fail "state file lacks rolled_back="
    for w in 'writes made since the cutover are not in this database' 'revert the pin commit before the next deploy' 'repo_pgdata19'; do
        echo "${OUT}" | grep -q -- "${w}" || fail "warning lacks: ${w}"$'\n'"${OUT}"
    done
    ok "pg_rollback_steps_in_order"
}

test_pg_rollback_single_topology_refused() {
    setup; git_sandbox
    FAKE_BG=0 FAKE_VOLUME_EXISTS=1 FAKE_STATE="${ROLLBACK_STATE}" FAKE_VERSION=180007 FAKE_NEW_VERSION=180007 run_pgr v-old
    [[ "${RC}" -eq 2 ]] || fail "expected exit 2, got ${RC}: ${OUT}"
    echo "${OUT}" | grep -q 'blue/green' || fail "refusal does not say blue/green: ${OUT}"
    [[ "$(cmds | wc -l)" -eq 1 ]] || fail "more than the topology query ran: $(cmds)"
    ok "pg_rollback refuses the single topology"
}

# A failure after the db is removed names the one way on: re-run pg-rollback (it resets the lease; up -d does not).
test_pg_rollback_failure_hints_rerun() {
    local on
    for on in 'up -d --no-deps db' 'Health.Status' 'pg_isready'; do
        setup; git_sandbox
        FAKE_SSH_FAIL_ON="${on}" FAKE_VOLUME_EXISTS=1 FAKE_STATE="${ROLLBACK_STATE}" FAKE_VERSION=180007 FAKE_NEW_VERSION=180007 run_pgr v-old
        [[ "${RC}" -eq 1 ]] || fail "${on}: expected exit 1, got ${RC}: ${OUT}"
        echo "${OUT}" | grep -q 're-run bin/remote.sh pg-rollback v-old' || fail "${on}: no re-run hint: ${OUT}"
        ! echo "${OUT}" | grep -q 'container.sh -e prod up -d' || fail "${on}: suggests a bare up -d: ${OUT}"
        [[ -z "$(line_of 'reset-lease')" ]] || fail "${on}: apps started"
    done
    ok "pg_rollback failures hint at re-running pg-rollback"
}

test_pg_rollback_refuses_without_old_volume() {
    setup; git_sandbox
    FAKE_STATE="${ROLLBACK_STATE}" FAKE_SSH_FAIL_ON='volume inspect' run_pgr v-old
    [[ "${RC}" -eq 2 ]] || fail "expected exit 2, got ${RC}: ${OUT}"
    echo "${OUT}" | grep -qw repo_pgdata || fail "does not name the volume: ${OUT}"
    ! cmds | grep -q 'rm -' || fail "refusal ran rm"
    ! cmds | grep -q 'flock' || fail "refusal took the lock"
    # volume reported absent (inspect answers "no")
    setup; git_sandbox
    FAKE_STATE="${ROLLBACK_STATE}" run_pgr v-old
    [[ "${RC}" -eq 2 ]] || fail "absent volume: expected exit 2, got ${RC}: ${OUT}"
    ! cmds | grep -q 'rm -' || fail "refusal ran rm"
    ok "pg_rollback_refuses_without_old_volume"
}

test_pg_rollback_refuses_without_state() {
    setup; git_sandbox
    FAKE_VOLUME_EXISTS=1 run_pgr v-old
    [[ "${RC}" -eq 2 ]] || fail "expected exit 2, got ${RC}: ${OUT}"
    echo "${OUT}" | grep -q 'pg-upgrade-state' || fail "does not name the state file: ${OUT}"
    ! cmds | grep -q 'rm -' || fail "refusal ran rm"
    ok "pg_rollback refuses without a state file"
}

test_pg_rollback_refuses_ref_without_older_major() {
    setup; git_sandbox
    FAKE_VOLUME_EXISTS=1 FAKE_STATE="${ROLLBACK_STATE}" run_pgr HEAD
    [[ "${RC}" -eq 2 ]] || fail "expected exit 2, got ${RC}: ${OUT}"
    ! cmds | grep -q 'rm -' || fail "refusal ran rm"
    ! cmds | grep -q 'flock' || fail "refusal took the lock"
    setup; git_sandbox
    FAKE_VOLUME_EXISTS=1 FAKE_STATE="${ROLLBACK_STATE}" run_pgr no-such-ref
    [[ "${RC}" -eq 2 ]] || fail "unknown ref: expected exit 2, got ${RC}: ${OUT}"
    ! cmds | grep -q 'rm -' || fail "refusal ran rm"
    ok "pg_rollback_refuses_ref_without_older_major"
}

test_pg_rollback_requires_ref() {
    setup; git_sandbox
    run_pgr
    [[ "${RC}" -eq 2 ]] || fail "expected exit 2, got ${RC}: ${OUT}"
    echo "${OUT}" | grep -q 'missing REF' || fail "no 'missing REF': ${OUT}"
    [[ -z "${TRACE}" ]] || fail "contacted the host without a REF"
    ok "pg_rollback_requires_ref"
}

test_pg_rollback_wrong_server_major_leaves_apps_down() {
    setup; git_sandbox
    FAKE_VOLUME_EXISTS=1 FAKE_STATE="${ROLLBACK_STATE}" FAKE_NEW_VERSION=190000 FAKE_VERSION=190000 run_pgr v-old
    [[ "${RC}" -eq 1 ]] || fail "expected exit 1, got ${RC}: ${OUT}"
    local u; u="$(need 'up -d --no-deps db')"
    [[ -z "$(line_of 'up -d --no-recreate' "${u}")" && -z "$(line_of 'reset-lease' "${u}")" ]] || fail "apps started on the wrong server major"
    ! printf '%s\n' "${TRACE}" | grep -q 'STDIN: rolled_back=' || fail "rolled_back recorded on failure"
    ok "pg_rollback wrong server major leaves apps down"
}

test_pg_rollback_dry_run() {
    setup; git_sandbox
    out="$(cd "${SB}" && DRY_RUN_TOPOLOGY=bluegreen PATH="${SB}/stub:${PATH}" "${SB}/bin/remote.sh" --dry-run pg-rollback v-old 2>&1 </dev/null)" \
        || fail "dry run failed: ${out}"
    for p in 'rm -s -f wikantik-blue' 'rm -s -f db' 'docker-compose.yml.pg-upgrade' 'no-deps db' 'reset-lease'; do
        echo "${out}" | grep -q -- "${p}" || fail "dry run lacks ${p}"$'\n'"${out}"
    done
    ok "pg_rollback dry run prints the plan"
}

# Executes the generated remote commands for the compose shipping and the db start, away from the repo dir.
test_pg_rollback_remote_commands_execute() {
    setup; git_sandbox
    local repo="${SB}/repo" home="${SB}/home" log="${SB}/docker.log"
    sed -i "s#/tmp/repo#${repo}#" "${SB}/remote.env"
    mkdir -p "${repo}/bin" "${home}"
    printf 'CURRENT\n' > "${repo}/docker-compose.yml"
    cat > "${repo}/bin/container.sh" <<'FAKE'
#!/usr/bin/env bash
{ echo "PWD=${PWD}"; echo "ARGS=$*"; } >> "${FAKE_DOCKER_LOG}"
FAKE
    chmod +x "${repo}/bin/container.sh"
    FAKE_VOLUME_EXISTS=1 FAKE_STATE="${ROLLBACK_STATE}" FAKE_VERSION=180007 FAKE_NEW_VERSION=180007 run_pgr v-old
    rb_ok
    local c
    c="$(cmds | grep -E -m1 'mv docker-compose.yml.new docker-compose.yml' | sed 's/^CMD: //')"
    [[ -n "${c}" ]] || fail "no ship command traced"
    ( cd "${home}" && bash -c "${c}" < <(git -C "${SB}" show v-old:docker-compose.yml) ) || fail "ship command failed: ${c}"
    [[ "$(cat "${repo}/docker-compose.yml.pg-upgrade")" == CURRENT ]] || fail "current file not backed up"
    cmp -s "${repo}/docker-compose.yml" <(git -C "${SB}" show v-old:docker-compose.yml) || fail "REF file not in place"
    [[ ! -e "${repo}/docker-compose.yml.new" ]] || fail "temp file left behind"
    # A re-run (the host already has REF's file) keeps the saved new-major file.
    ( cd "${home}" && bash -c "${c}" < <(git -C "${SB}" show v-old:docker-compose.yml) ) || fail "ship re-run failed: ${c}"
    [[ "$(cat "${repo}/docker-compose.yml.pg-upgrade")" == CURRENT ]] || fail "a re-run clobbered docker-compose.yml.pg-upgrade"
    c="$(cmds | grep -E -m1 'up -d --no-deps db' | sed 's/^CMD: //')"
    : > "${log}"
    ( cd "${home}" && FAKE_DOCKER_LOG="${log}" bash -c "${c}" </dev/null ) || fail "db start failed: ${c}"
    grep -qx "PWD=${repo}" "${log}" || fail "db start ran outside the repo dir: $(cat "${log}")"
    grep -q 'ARGS=-e prod up -d --no-deps db' "${log}" || fail "db start args: $(cat "${log}")"
    ok "pg_rollback remote commands execute correctly"
}

test_pg_rollback_help() {
    setup
    out="$(PATH="${SB}/stub:${PATH}" "${SB}/bin/remote.sh" pg-rollback --help 2>&1)" || fail "--help failed"
    echo "${out}" | grep -q 'pg-rollback' || fail "no help text"
    echo "${out}" | grep -q 'REF' || fail "help does not define REF"
    ok "pg-rollback --help"
}

test_pg_rollback_refuses_ref_not_matching_state() {
    local st
    # REF major (18) differs from old_image's major (17)
    setup; git_sandbox
    st="${ROLLBACK_STATE//0.8.6-pg18/0.7.0-pg17}"
    FAKE_VOLUME_EXISTS=1 FAKE_STATE="${st}" run_pgr v-old
    [[ "${RC}" -eq 2 ]] || fail "major mismatch: expected exit 2, got ${RC}: ${OUT}"
    ! cmds | grep -q 'rm -' || fail "refusal ran rm"
    ! cmds | grep -q 'flock' || fail "refusal took the lock"
    # REF's volume key (pgdata) does not give old_volume
    setup; git_sandbox
    st="${ROLLBACK_STATE//old_volume=repo_pgdata/old_volume=repo_pgdata17}"
    FAKE_VOLUME_EXISTS=1 FAKE_STATE="${st}" run_pgr v-old
    [[ "${RC}" -eq 2 ]] || fail "volume mismatch: expected exit 2, got ${RC}: ${OUT}"
    echo "${OUT}" | grep -q 'repo_pgdata17' || fail "does not name the recorded volume: ${OUT}"
    ! cmds | grep -q 'rm -' || fail "refusal ran rm"
    ! cmds | grep -q 'flock' || fail "refusal took the lock"
    ok "pg_rollback refuses a REF that does not match the recorded old image and volume"
}

test_pg_rollback_mount_mismatch_leaves_apps_down() {
    setup; git_sandbox
    FAKE_RUN_VOLUME=repo_empty FAKE_VOLUME_EXISTS=1 FAKE_STATE="${ROLLBACK_STATE}" FAKE_VERSION=180007 FAKE_NEW_VERSION=180007 run_pgr v-old
    [[ "${RC}" -eq 1 ]] || fail "expected exit 1, got ${RC}: ${OUT}"
    echo "${OUT}" | grep -q 'repo_empty' || fail "does not name the mounted volume: ${OUT}"
    local u; u="$(need 'up -d --no-deps db')"
    [[ -z "$(line_of 'up -d$' "${u}")" && -z "$(line_of 'reset-lease' "${u}")" ]] || fail "apps started on the wrong volume"
    ! printf '%s\n' "${TRACE}" | grep -q 'STDIN: rolled_back=' || fail "rolled_back recorded on failure"
    ok "pg_rollback mount mismatch leaves apps down"
}

test_pg_rollback_requires_ref
test_pg_rollback_help
test_pg_rollback_steps_in_order
test_pg_rollback_single_topology_refused
test_pg_rollback_failure_hints_rerun
test_pg_rollback_refuses_without_old_volume
test_pg_rollback_refuses_without_state
test_pg_rollback_refuses_ref_without_older_major
test_pg_rollback_wrong_server_major_leaves_apps_down
test_pg_rollback_refuses_ref_not_matching_state
test_pg_rollback_mount_mismatch_leaves_apps_down
test_pg_rollback_dry_run
test_pg_rollback_remote_commands_execute
echo "all pg-upgrade tests passed"

# Hints written for the operator who runs them by hand must match what pg-upgrade does itself.
test_restore_next_step_hint_overridden() {
    setup; FAKE_BG=1 run_pgu
    [[ "${RC}" -eq 0 ]] || fail "rc=${RC}: ${OUT}"
    local hint='pg-upgrade: ignore restore.sh'"'"'s "next step" above; pg-upgrade starts the apps itself after the checks.'
    echo "${OUT}" | grep -qF -- "${hint}" || fail "no override of restore.sh's next-step hint: ${OUT}"
    local h r
    h="$(echo "${OUT}" | grep -nF -- "${hint}" | head -n1 | cut -d: -f1)"
    r="$(echo "${OUT}" | grep -n 'pg-upgrade 8/9' | head -n1 | cut -d: -f1)"
    [[ -n "${r}" && "${h}" -gt "${r}" ]] || fail "hint is not after the step 8 banner"
    ok "pg_upgrade overrides restore.sh's next-step hint"
}

test_step9_hint_retags() {
    setup; FAKE_SSH_FAIL_ON='reset-lease' run_pgu
    echo "${OUT}" | grep -q 'retag wikantik:latest' || fail "step-9 hint lacks the retag: ${OUT}"
    echo "${OUT}" | grep -qF "docker tag \"\$(docker inspect -f '{{.Image}}' \"\$(bin/container.sh -e prod ps -q wikantik)\")\" wikantik:latest" || fail "no retag command: ${OUT}"
    ok "pg_upgrade step-9 failure hint includes the retag"
}

test_rolled_back_same_major_is_nothing_to_do() {
    setup; FAKE_VERSION=190000 FAKE_RUN_VOLUME=repo_pgdata FAKE_VOLUMES='repo_pgdata19\nrepo_pgdata' \
        FAKE_STATE='old_volume=repo_pgdata\nnew_volume=repo_pgdata19\nfinished=2026-12-10T10:00:00Z\nrolled_back=2026-12-10T11:00:00Z' run_pgu
    [[ "${RC}" -eq 0 ]] || fail "expected exit 0, got ${RC}: ${OUT}"
    echo "${OUT}" | grep -qF 'pg-upgrade: the last pg-upgrade was rolled back and the database runs on repo_pgdata; nothing to do.' || fail "message: ${OUT}"
    ! cmds | grep -q 'rm -' || fail "ran rm"
    ! cmds | grep -q 'flock' || fail "took the lock"
    ! cmds | grep -q 'up -d' || fail "started something"
    # rolled back, but the running volume is the new one: still refused
    setup; FAKE_VERSION=190000 FAKE_RUN_VOLUME=repo_pgdata19 FAKE_VOLUMES='repo_pgdata19\nrepo_pgdata' \
        FAKE_STATE='old_volume=repo_pgdata\nnew_volume=repo_pgdata19\nfinished=2026-12-10T10:00:00Z\nrolled_back=2026-12-10T11:00:00Z' run_pgu
    [[ "${RC}" -eq 2 ]] || fail "new volume running: expected exit 2, got ${RC}: ${OUT}"
    # a later verified= after the rollback on the old volume is not "last line rolled_back": still refused
    setup; FAKE_VERSION=190000 FAKE_RUN_VOLUME=repo_pgdata FAKE_VOLUMES='repo_pgdata19\nrepo_pgdata' \
        FAKE_STATE='old_volume=repo_pgdata\nnew_volume=repo_pgdata19\nrolled_back=2026-12-10T11:00:00Z\nverified=2026-12-10T12:00:00Z' run_pgu
    [[ "${RC}" -eq 2 ]] || fail "verified after rollback: expected exit 2, got ${RC}: ${OUT}"
    ok "pg_upgrade after a completed rollback says nothing to do"
}

test_stale_compose_redeploy_hint() {
    setup; FAKE_SSH_FAIL_ON='restore /backups/' run_pgu
    echo "${OUT}" | grep -q 'remove docker-compose.yml.pg-upgrade' || fail "swap-failure hint lacks the stale-file warning: ${OUT}"
    setup; git_sandbox
    FAKE_BG=1 FAKE_VOLUME_EXISTS=1 FAKE_STATE="${ROLLBACK_STATE}" FAKE_VERSION=180007 FAKE_NEW_VERSION=180007 run_pgr v-old
    rb_ok
    echo "${OUT}" | grep -q 'remove docker-compose.yml.pg-upgrade' || fail "pg-rollback text lacks the stale-file warning: ${OUT}"
    ok "redeploy hints say to remove docker-compose.yml.pg-upgrade first"
}
test_restore_next_step_hint_overridden
test_step9_hint_retags
test_rolled_back_same_major_is_nothing_to_do
test_stale_compose_redeploy_hint
