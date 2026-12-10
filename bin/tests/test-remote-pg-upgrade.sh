#!/usr/bin/env bash
# Tests for `bin/remote.sh pg-upgrade` and `pg-rollback`. The ssh stub logs every remote command (and its stdin) to a
# trace and answers the queries pg-upgrade asks from canned FAKE_* knobs; nothing touches a real host.
#
# Knobs (environment of the run): FAKE_BG=1 (blue/green host), FAKE_VERSION (server_version_num
# before the swap, default 180007), FAKE_NEW_VERSION (after, default 190000), FAKE_VOLUME_EXISTS=1,
# FAKE_AVAIL (bytes free), FAKE_DBSIZE, FAKE_BEFORE_COUNTS / FAKE_AFTER_COUNTS, FAKE_SSH_FAIL_ON=<regex>
# (exit 1 when the remote command matches).
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "${REPO_ROOT}"

TMPS=()
cleanup() { local d; for d in "${TMPS[@]+"${TMPS[@]}"}"; do [[ -d "${d}" ]] && rm -rf "${d}"; done; return 0; }
trap cleanup EXIT
fail() { echo "FAIL: $*" >&2; exit 1; }
ok()   { echo "ok: $*"; }

CONFIG_JSON='{"name":"repo","services":{"db":{"image":"pgvector/pgvector:0.8.7-pg19@sha256:abc","volumes":[{"type":"volume","source":"pgdata19","target":"/var/lib/postgresql"}]}},"volumes":{"pgdata19":{"name":"repo_pgdata19"}}}'

# setup — a sandbox with remote.sh, a remote.env and the stubs; sets SB.
setup() {
    SB="$(mktemp -d)"; TMPS+=("${SB}")
    mkdir -p "${SB}/bin" "${SB}/stub"
    cp bin/remote.sh "${SB}/bin/"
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
[ -t 0 ] || stdin="$(cat)"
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
    *.topology*) [ "${FAKE_BG:-0}" = 1 ] && echo bluegreen; exit 0 ;;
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
esac
exit 0
STUB
    chmod +x "${SB}/stub/ssh"
}

# run_pgu — runs pg-upgrade in the sandbox; sets OUT, RC, TRACE.
run_pgu() {
    RC=0
    : > "${SB}/trace"; rm -f "${SB}/trace.swapped"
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
    ! cmds | grep -q '/backups/pg-upgrade' || fail "a remote command touches /backups/pg-upgrade (BACKUP_DIR is pulled off-box)"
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
{ echo "PWD=${PWD}"; echo "ARGS=$*"; } >> "${FAKE_DOCKER_LOG}"
if [ ! -t 0 ]; then cat > "${FAKE_DOCKER_LOG}.stdin.$$"; fi
exit 0
FAKE
    chmod +x "${SB}/fakebin/docker"
    run_pgu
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
    local a b c d e f g h
    a="$(need 'docker rm -f')"
    b="$(need 'up -d --no-deps backup' "${a}")"
    c="$(need 'rm -s -f wikantik-blue wikantik-green' "${b}")"
    d="$(need 'backup daily' "${c}")"
    e="$(need 'rm -s -f db' "${d}")"
    f="$(need 'up -d --no-deps db' "${e}")"
    g="$(need 'restore /backups/daily/' "${f}")"
    h="$(need 'reset-lease' "${g}")"
    need 'up -d --no-recreate' "${h}" >/dev/null
    echo "${OUT}" | grep -q 'pg-upgrade 1/9' || fail "no step banner"
    echo "${OUT}" | grep -q 'pg-upgrade 9/9' || fail "no 9/9 banner"
    printf '%s\n' "${TRACE}" | grep -q 'old_volume=repo_pgdata' || fail "state file lacks old_volume"
    printf '%s\n' "${TRACE}" | grep -q 'new_volume=repo_pgdata19' || fail "state file lacks new_volume"
    printf '%s\n' "${TRACE}" | grep -q 'snapshot=/backups/daily/2026-12-10' || fail "state file lacks snapshot"
    printf '%s\n' "${TRACE}" | grep -q 'finished=' || fail "state file lacks finished"
    ok "pg_upgrade_steps_in_order"
}

test_single_topology_starts_apps() {
    setup; run_pgu
    [[ "${RC}" -eq 0 ]] || fail "rc=${RC}: ${OUT}"
    local g
    g="$(need 'restore /backups/daily/')"
    need 'up -d$' "${g}" >/dev/null
    ! cmds | grep -q reset-lease || fail "single host must not reset a lease"
    ok "pg_upgrade single topology starts apps plainly"
}

test_dry_run_trace() {
    setup
    out="$(DRY_RUN_TOPOLOGY=bluegreen PATH="${SB}/stub:${PATH}" "${SB}/bin/remote.sh" --dry-run pg-upgrade 2>&1 </dev/null)" \
        || fail "dry run failed: ${out}"
    for p in 'rm -f' 'no-deps backup' 'rm -s -f' 'backup daily' 'rm -s -f db' 'no-deps db' 'restore /backups/daily/' 'reset-lease'; do
        echo "${out}" | grep -q -- "${p}" || fail "dry run lacks ${p}"$'\n'"${out}"
    done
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
    ok "pg_upgrade refuses an ambiguous same-major state"
}

test_refuses_older_target() {
    setup; FAKE_VERSION=200000 run_pgu
    [[ "${RC}" -eq 2 ]] || fail "expected exit 2, got ${RC}: ${OUT}"
    ! cmds | grep -q 'rm -' || fail "refusal ran rm"
    ok "pg_upgrade_refuses_older_target"
}

test_refuses_existing_target_volume() {
    setup; FAKE_VOLUME_EXISTS=1 run_pgu
    [[ "${RC}" -eq 2 ]] || fail "expected exit 2, got ${RC}: ${OUT}"
    echo "${OUT}" | grep -qw 'repo_pgdata19' || fail "does not name the volume: ${OUT}"
    echo "${OUT}" | grep -qw 'repo_pgdata' || fail "does not name the running volume"
    ! cmds | grep -q 'rm -' || fail "refusal ran rm"
    ! cmds | grep -q 'flock' || fail "refusal took the lock"
    ok "pg_upgrade_refuses_existing_target_volume"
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
    local g; g="$(need 'restore /backups/daily/')"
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
    rs="$(need 'restore /backups/daily/' "${sw}")"
    [[ "${ap}" -lt "${rs}" ]] || fail "globals applied after the restore"
    ok "pg_upgrade carries the global roles"
}

test_role_mismatch_keeps_apps_down() {
    setup; FAKE_ROLES_AFTER='role wikantik login=t super=t' run_pgu
    [[ "${RC}" -eq 1 ]] || fail "expected exit 1, got ${RC}: ${OUT}"
    echo "${OUT}" | grep -q 'pg-rollback' || fail "no pg-rollback hint: ${OUT}"
    local g; g="$(need 'restore /backups/daily/')"
    [[ -z "$(line_of 'up -d' "${g}")" ]] || fail "apps started after a role mismatch"
    ok "pg_upgrade role mismatch keeps apps down"
}

test_globals_apply_failure_keeps_apps_down() {
    setup; FAKE_SSH_FAIL_ON='globals\.sql \|' run_pgu
    [[ "${RC}" -eq 1 ]] || fail "expected exit 1, got ${RC}: ${OUT}"
    echo "${OUT}" | grep -q 'pg-rollback' || fail "no pg-rollback hint"
    [[ -z "$(line_of 'restore /backups/daily/')" ]] || fail "restore ran after a failed globals apply"
    ok "pg_upgrade failed globals apply keeps apps down"
}

test_help_names_it
test_steps_in_order
test_single_topology_starts_apps
test_dry_run_trace
test_takes_deploy_lock
test_noop_when_already_on_target
test_same_major_ambiguous_refused
test_refuses_older_target
test_refuses_existing_target_volume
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
    : > "${SB}/trace"; rm -f "${SB}/trace.swapped"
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
    local l a b c d e f g h
    l="$(need 'flock')"
    a="$(need 'rm -s -f wikantik-blue wikantik-green' "${l}")"
    b="$(need 'rm -s -f db' "${a}")"
    c="$(need 'cp -p docker-compose.yml docker-compose.yml.pg-upgrade && cat > docker-compose.yml.new && mv docker-compose.yml.new docker-compose.yml' "${b}")"
    d="${c}"
    e="$(need 'up -d --no-deps db' "${d}")"
    f="$(need 'ps -q db' "${e}")"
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

test_pg_rollback_single_topology() {
    setup; git_sandbox
    FAKE_VOLUME_EXISTS=1 FAKE_STATE="${ROLLBACK_STATE}" FAKE_VERSION=180007 FAKE_NEW_VERSION=180007 run_pgr v-old
    rb_ok
    local g; g="$(need 'up -d --no-deps db')"
    need 'up -d$' "${g}" >/dev/null
    ! cmds | grep -q reset-lease || fail "single host must not reset a lease"
    ok "pg_rollback single topology"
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
    [[ -z "$(line_of 'up -d$' "${u}")" ]] || fail "apps started on the wrong server major"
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
test_pg_rollback_single_topology
test_pg_rollback_refuses_without_old_volume
test_pg_rollback_refuses_without_state
test_pg_rollback_refuses_ref_without_older_major
test_pg_rollback_wrong_server_major_leaves_apps_down
test_pg_rollback_refuses_ref_not_matching_state
test_pg_rollback_mount_mismatch_leaves_apps_down
test_pg_rollback_dry_run
test_pg_rollback_remote_commands_execute
echo "all pg-upgrade tests passed"
